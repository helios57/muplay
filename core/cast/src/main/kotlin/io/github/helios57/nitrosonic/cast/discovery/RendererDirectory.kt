package io.github.helios57.nitrosonic.cast.discovery

import io.github.helios57.nitrosonic.cast.net.LocalNetworkOnly
import io.github.helios57.nitrosonic.model.RememberedRenderer
import io.github.helios57.nitrosonic.model.RememberedRenderers
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What one discovery pass found, and what it looked for and could not find. */
data class DiscoveryResult(
  val devices: List<CastDevice>,
  /**
   * Remembered devices that answered neither the search nor a direct fetch.
   *
   * Surfaced rather than dropped: "Bedroom is not answering" is information a user can act on, and
   * an empty picker is not. Task 10 renders these greyed out with that wording.
   */
  val unreachable: List<RememberedRenderer>,
)

/**
 * Discovery, deduplication, ordering, and the fallback spec section 12 calls required.
 *
 * The fallback has **three layers**, and each exists because the one before it has a case it
 * cannot cover:
 *
 * 1. **Multicast M-SEARCH.** Fails entirely across a VPN tunnel -- an app cannot escape a VPN
 *    without `allowBypass()`, and multicast does not cross one regardless.
 * 2. **Re-fetch a remembered `LOCATION` directly.** Covers Sonos completely, because Sonos serves
 *    its description on port 1400 and that port has never moved. One HTTP GET, and the `UDN` in
 *    the response confirms it is still the same device rather than a new one on a recycled IP.
 * 3. **Unicast M-SEARCH to the remembered host.** Covers the generic DLNA renderer that binds an
 *    **ephemeral** port for its description server, so its `LOCATION` changes on every reboot and
 *    layer 2 fetches a dead port. The unicast reply carries the new `LOCATION`.
 *
 * Layer 3 is not redundant with layer 2 and layer 2 is not redundant with layer 3; each covers a
 * class of device the other misses, which is why both are here and why a plan reviewer should
 * expect to see both.
 *
 * @param destinations where a search is sent. Production passes
 *   `DatagramSsdpTransport::multicastDestinations`; the tests pass one loopback endpoint, which
 *   exercises layer 1's code over layer 3's transport.
 * @param http fetches a description document, or returns `null` if it cannot. A function rather
 *   than a [io.github.helios57.nitrosonic.cast.http.CastHttpClient] so that a test can serve documents without a
 *   device; production passes [DescriptionFetcher.overHttp]. It is **blocking**, and is called on
 *   [Dispatchers.IO] here so that a caller on the main thread does not have to know that.
 */
class RendererDirectory(
  private val transport: SsdpTransport,
  private val destinations: () -> List<InetSocketAddress>,
  private val http: (URI) -> String?,
  private val remembered: RememberedRenderers,
  private val listenWindowMs: Long = DEFAULT_LISTEN_WINDOW_MS,
) {

  /**
   * How many descriptions are fetched at once.
   *
   * Whoever is on this network decides how many devices announce themselves, and the threads these
   * fetches block are the ones the rest of the app reads its files with.
   */
  private val fetching = Dispatchers.IO.limitedParallelism(FETCHES_AT_ONCE)

  /**
   * One discovery pass, reported as it goes. The **last** result is the complete one, and the only
   * one that says who is [DiscoveryResult.unreachable].
   *
   * Everything here waits for a network, so nothing here waits for anything else. The speakers in
   * the house are nearly always speakers this app has met, and those answer a direct fetch at once:
   * they are reported then, not when the listen window closes. One of them being switched off costs
   * a connect timeout and a listen window of its own, which used to be paid per speaker, in a row,
   * before the first name appeared.
   */
  fun discover(mxSeconds: Int? = SsdpSearch.DEFAULT_MX_SECONDS): Flow<DiscoveryResult> = channelFlow {
    val answering = MutableStateFlow(emptyMap<String, CastDevice>())
    val progress = answering
      .onEach { if (it.isNotEmpty()) send(DiscoveryResult(inOrder(it), emptyList())) }
      .launchIn(this)
    val searches = destinations().map { destination ->
      async { search(destination, mxSeconds) }
    }
    val known = remembered.load()
    val recoveries = known.map { candidate ->
      candidate.udn to launch {
        val device = recover(candidate) ?: return@launch
        // What was announced a moment ago is newer than what was remembered, so it is not replaced.
        answering.update { if (device.udn in it) it else it + (device.udn to device) }
      }
    }

    // One device answers once per matching search target, and may answer for each of its parts: a
    // Sonos announces itself and the renderer inside it, all with one `LOCATION`. It may also have
    // several: a NAS has one for each network it is in, and not all of them are the phone's.
    //
    // The UDN in the description must be one that was announced. Identity comes from the
    // DESCRIPTION, and `remember()` below persists it: without this check a device announcing junk
    // and describing `uuid:REAL-SONOS` would write its own address into the store under that name,
    // to be preferred by `recover()` long after it has left the network. It does not stop an
    // impostor that copies the real UDN into both halves; nothing in unauthenticated SSDP can.
    val found = searches.awaitAll().flatten()
      .groupBy({ it.location }, { it.udn })
      .map { (location, announced) ->
        async {
          val met = answering.value.values.firstOrNull { it.descriptionUrl == location && it.udn in announced }
          val device = met ?: describe(location)?.takeIf { it.isAnyOf(announced) }?.device ?: return@async null
          val itself = device.udn in announced
          // Listed now: an address that does not answer takes a connect timeout to say so.
          if (itself) answering.update { if (device.udn in it) it else it + (device.udn to device) }
          device to itself
        }
      }
      .awaitAll().filterNotNull()
    // A device that answered for itself outranks one that only says it contains what answered, and
    // of two addresses the one announced first is taken.
    val (themselves, containers) = found.partition { (_, itself) -> itself }
    answering.update { met ->
      containers.associate { (device) -> device.udn to device } + met +
        themselves.asReversed().associate { (device) -> device.udn to device }
    }

    recoveries.forEach { (udn, recovery) ->
      if (udn in answering.value) recovery.cancel() else recovery.join()
    }
    progress.cancelAndJoin()
    val devices = inOrder(answering.value)
    val stillMissing = known.filterNot { it.udn in answering.value }
      .sortedWith(compareBy({ it.friendlyName.lowercase() }, { it.udn }))

    // The devices that answered, **then** the ones that did not -- not the answering ones alone.
    // Writing only `devices` here would forget a speaker the moment one discovery pass failed to
    // reach it, which is precisely the run this store exists for: the next open would have no
    // fallback URL to try and nothing to name in the "not answering" list. The order matters
    // because the store is bounded ([RememberedRenderers.MAX_REMEMBERED]) and truncates from the
    // end, so a device that is on the air outranks one that is not.
    remembered.remember(devices.map { it.remembered() } + stillMissing)
    send(DiscoveryResult(devices, stillMissing))
  }

  /**
   * Sorted here and nowhere else. Arrival order is a property of the network, and a picker whose
   * entries move between openings is one a user cannot build a habit with. Case-insensitive by
   * name, then by UDN so two identically-named speakers have a stable order rather than an
   * arbitrary one.
   */
  private fun inOrder(devices: Map<String, CastDevice>): List<CastDevice> =
    devices.values.sortedWith(BY_NAME_THEN_UDN)

  /** A socket the system will not open -- no network, or a VPN that forbids it -- found nothing. */
  private suspend fun search(destination: InetSocketAddress, mxSeconds: Int?): List<SsdpResponse> =
    try {
      transport.search(destination, SEARCH_TARGETS, mxSeconds, listenWindowMs)
    } catch (unusable: IOException) {
      emptyList()
    }

  /** Layer 2, then layer 3. */
  private suspend fun recover(candidate: RememberedRenderer): CastDevice? {
    val stored = runCatching { URI(candidate.descriptionUrl) }.getOrNull() ?: return null
    // The UDN check is what makes this a recovery rather than a guess: a DHCP lease that moved to
    // a different device answers this URL perfectly well, and casting to it would send someone
    // else's speaker a track.
    describe(stored)?.device?.let { if (it.udn == candidate.udn) return it }
    return unicastSearch(stored, candidate)
  }

  /**
   * Layer 3: ask the remembered **host** directly, on the SSDP port, and take the fresh `LOCATION`
   * out of its reply.
   *
   * Sent with no `MX`, per UPnP Device Architecture 1.1 section 1.3.3 -- there is one recipient,
   * so there is nothing to spread replies over.
   *
   * What answers may be the renderer inside the device, under a UDN of its own, so the replies are
   * followed whatever they name. The description says whose they are.
   */
  private suspend fun unicastSearch(stored: URI, candidate: RememberedRenderer): CastDevice? {
    val host = stored.host ?: return null
    val address = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return null
    // The stored URL came from a device on the network and has been round-tripped through disk
    // since. The local-network rule applies to a remembered address exactly as it applies to a
    // freshly announced one; without this, a poisoned store is a datagram to the internet.
    if (!LocalNetworkOnly.isLocal(address)) return null

    return search(InetSocketAddress(address, SsdpSearch.PORT), mxSeconds = null)
      .sortedByDescending { it.udn == candidate.udn }
      .map { it.location }
      .distinct()
      .take(MAX_UNICAST_REPLIES)
      .firstNotNullOfOrNull { location ->
        describe(location)?.device?.takeIf { it.udn == candidate.udn }
      }
  }

  /** A castable device, and every UDN in the description it came from. */
  private class Described(val device: CastDevice, private val udns: Set<String>) {
    fun isAnyOf(announced: List<String>): Boolean = announced.any { it in udns }
  }

  private suspend fun describe(location: URI): Described? {
    // Per-device `runCatching`, deliberately, and not one around the whole loop: one dead or
    // malformed device on the network must not empty the picker of the working ones.
    val xml = withContext(fetching) { runCatching { http(location) }.getOrNull() } ?: return null
    val root = runCatching { DeviceDescription.parse(xml, location) }.getOrNull() ?: return null
    return CastDevice.from(root, location)?.let { device ->
      Described(device, root.flatten().map { it.udn }.toSet())
    }
  }

  companion object {
    /**
     * Both targets, in this order. A generic renderer answers only the first; some Sonos firmware
     * answers the second more reliably than the first, and the second also identifies the device
     * as a Sonos before its description has been read.
     */
    val SEARCH_TARGETS: List<String> =
      listOf(SsdpSearch.TARGET_MEDIA_RENDERER, SsdpSearch.TARGET_SONOS_ZONE_PLAYER)

    /** `MX` is 2 s, so 3 s covers the slowest conformant reply plus the round trip. */
    const val DEFAULT_LISTEN_WINDOW_MS: Long = 3_000L

    private const val FETCHES_AT_ONCE = 8

    /** How many different descriptions one host's unicast replies may have this app fetch. */
    private const val MAX_UNICAST_REPLIES = 4

    private val BY_NAME_THEN_UDN: Comparator<CastDevice> =
      compareBy({ it.friendlyName.lowercase() }, { it.udn })
  }
}
