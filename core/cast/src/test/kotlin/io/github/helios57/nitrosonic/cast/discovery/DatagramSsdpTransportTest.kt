package io.github.helios57.nitrosonic.cast.discovery

import io.github.helios57.nitrosonic.cast.fake.FakeSsdpResponder
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

/**
 * The real UDP transport, against three real responders on loopback.
 *
 * The destination here is a **unicast** one, and that is not a test-only shape: UPnP Device
 * Architecture 1.1 section 1.3.3's unicast M-SEARCH is the fallback spec section 12 calls
 * required, because multicast does not cross a VPN tunnel. What no tier of this project's CI can
 * exercise is multicast *delivery*; `SsdpSearchTest` shrinks that gap to one constant
 * (`MULTICAST_ENDPOINT`) and one header line (`HOST`), both asserted there.
 */
class DatagramSsdpTransportTest {

  private var responder: FakeSsdpResponder? = null

  @AfterEach
  fun tearDown() {
    responder?.close()
  }

  private val transport = DatagramSsdpTransport()

  @Test
  fun `replies come back parsed, and a device that answers a different target does not`() = runTest {
    // Three responders, one of which must not appear -- the router answers an ST nobody searched
    // for, which is exactly what a home network looks like.
    val ssdp = start(
      FakeSsdpResponder.Responder("http://127.0.0.1:1400/kitchen.xml", "uuid:RINCON_AAA", listOf(SsdpSearch.TARGET_MEDIA_RENDERER)),
      FakeSsdpResponder.Responder("http://127.0.0.1:1401/zone.xml", "uuid:RINCON_BBB", listOf(SsdpSearch.TARGET_SONOS_ZONE_PLAYER)),
      FakeSsdpResponder.Responder("http://127.0.0.1:1402/router.xml", "uuid:igd-ccc", listOf("urn:schemas-upnp-org:device:InternetGatewayDevice:1")),
    )

    val responses = transport.search(ssdp.endpoint, RendererDirectory.SEARCH_TARGETS, null, WINDOW_MS)

    // Arrival order is a property of the network and is deliberately not asserted here -- it is
    // asserted where it is a product requirement, in RendererDirectoryTest's ordering tests.
    assertThat(responses.map { it.udn }).containsExactlyInAnyOrder("uuid:RINCON_AAA", "uuid:RINCON_BBB")
    assertThat(responses.map { it.searchTarget }).containsExactlyInAnyOrder(
      SsdpSearch.TARGET_MEDIA_RENDERER,
      SsdpSearch.TARGET_SONOS_ZONE_PLAYER,
    )
    assertThat(responses.single { it.udn == "uuid:RINCON_AAA" }.location.toString())
      .isEqualTo("http://127.0.0.1:1400/kitchen.xml")
    assertThat(responses.single { it.udn == "uuid:RINCON_AAA" }.server)
      .isEqualTo("Linux UPnP/1.0 NitrosonicFake/1.0")
    assertThat(responses.single { it.udn == "uuid:RINCON_AAA" }.from.hostAddress).isEqualTo("127.0.0.1")
  }

  @Test
  fun `the bytes that leave the socket are exactly what SsdpSearch renders, one datagram per target`() = runTest {
    val ssdp = start()

    transport.search(ssdp.endpoint, RendererDirectory.SEARCH_TARGETS, mxSeconds = 2, listenWindowMs = WINDOW_MS)

    // Byte-for-byte, and in target order. Asserted on what the responder *received*, not on what
    // this test passed in: a transport that rendered its own head, or that sent one datagram for
    // two targets, is invisible to any assertion made on the argument side.
    assertThat(ssdp.searches).containsExactly(
      String(SsdpSearch.request("127.0.0.1", ssdp.endpoint.port, SsdpSearch.TARGET_MEDIA_RENDERER, 2), Charsets.US_ASCII),
      String(SsdpSearch.request("127.0.0.1", ssdp.endpoint.port, SsdpSearch.TARGET_SONOS_ZONE_PLAYER, 2), Charsets.US_ASCII),
    )
  }

  @Test
  fun `the mx the caller passes reaches the wire, and null means no MX line at all`() = runTest {
    // Two observations of one argument, at the layer it is actually applied. A transport that
    // dropped `mxSeconds` on the floor and always sent DEFAULT_MX_SECONDS passes every
    // response-side assertion in this class.
    val withMx = start()
    transport.search(withMx.endpoint, listOf(SsdpSearch.TARGET_MEDIA_RENDERER), mxSeconds = 4, listenWindowMs = WINDOW_MS)
    assertThat(withMx.searches.single()).contains("MX: 4\r\n")
    withMx.close()

    val withoutMx = start()
    transport.search(withoutMx.endpoint, listOf(SsdpSearch.TARGET_MEDIA_RENDERER), mxSeconds = null, listenWindowMs = WINDOW_MS)
    assertThat(withoutMx.searches.single()).doesNotContain("MX")
  }

  /**
   * The silent-truncation trap, and the reason this transport refuses a full-buffer datagram.
   *
   * `recvfrom` truncates without a flag, an exception or a short-read signal, and the header
   * parser is deliberately tolerant of a block that ends without its blank line -- so a `LOCATION`
   * clipped at the buffer boundary parses as a **real, shorter URL**, and this app then fetches a
   * device description from somewhere else with nothing logged anywhere.
   *
   * The reply is built byte by byte here rather than by padding a header, because the defect
   * lives at a byte offset: the cut has to land *inside* the `LOCATION` value, with `ST` and `USN`
   * already read, or the reply is discarded for a different reason and the test proves nothing.
   * (It was: the first version of this test padded `SERVER`, the cut landed before `ST`, and
   * removing the guard left it green.)
   *
   * Both sides of the boundary are observed, because "drop the oversized" and "drop everything
   * big" are the same test otherwise.
   */
  @Test
  fun `a reply too big for the receive buffer is dropped rather than parsed as a short one`() = runTest {
    val ssdp = start(
      FakeSsdpResponder.Responder(
        "unused", "uuid:clipped", listOf(SsdpSearch.TARGET_MEDIA_RENDERER),
        rawReply = clippedReply(udn = "uuid:clipped"),
      ),
      // One byte under the buffer: the same shape, not truncated, and it must still come back.
      FakeSsdpResponder.Responder(
        "unused", "uuid:large", listOf(SsdpSearch.TARGET_MEDIA_RENDERER),
        rawReply = reply(udn = "uuid:large", totalBytes = 4_095),
      ),
      FakeSsdpResponder.Responder(
        "http://127.0.0.1:1402/small.xml", "uuid:small", listOf(SsdpSearch.TARGET_MEDIA_RENDERER),
      ),
    )

    val responses = transport.search(ssdp.endpoint, RendererDirectory.SEARCH_TARGETS, null, WINDOW_MS)

    assertThat(responses.map { it.udn }).containsExactlyInAnyOrder("uuid:large", "uuid:small")
    // Not merely absent from the udn list. Without the guard the clipped reply parses, and what
    // it produces is a *plausible* location -- `http://127.0.0.1:1400/xml` rather than
    // `.../xml/device_description.xml` -- which is why this asserts the exact URLs that survived.
    assertThat(responses.map { it.location.toString() }).containsExactlyInAnyOrder(
      "http://127.0.0.1:1400/xml/device_description.xml",
      "http://127.0.0.1:1402/small.xml",
    )
  }

  /** A well-formed reply of exactly [totalBytes], `LOCATION` last. */
  private fun reply(udn: String, totalBytes: Int): String =
    head(udn) + "P".repeat(totalBytes - head(udn).length - TAIL.length) + TAIL

  /**
   * A reply whose `LOCATION` straddles the receive buffer's last byte: everything up to
   * `http://127.0.0.1:1400/xml` is inside the buffer and `/device_description.xml` is past it.
   *
   * The arithmetic is the whole point. A reply merely *longer* than the buffer is cut wherever it
   * happens to be cut, and in the first version of this test that was before `ST` -- so the reply
   * was dropped for a missing `ST` and the guard under test was never reached.
   */
  private fun clippedReply(udn: String): String {
    val upToCut = "\r\nLOCATION: http://127.0.0.1:1400/xml"
    val padding = RECEIVE_BUFFER_BYTES - head(udn).length - upToCut.length
    return head(udn) + "P".repeat(padding) + upToCut + "/device_description.xml\r\n\r\n"
  }

  private fun head(udn: String) =
    "HTTP/1.1 200 OK\r\nEXT:\r\nST: ${SsdpSearch.TARGET_MEDIA_RENDERER}\r\n" +
      "USN: $udn::${SsdpSearch.TARGET_MEDIA_RENDERER}\r\nX-Pad: "

  @Test
  fun `a network with nothing on it yields an empty list rather than hanging`() = runTest {
    val ssdp = start()

    assertThat(transport.search(ssdp.endpoint, RendererDirectory.SEARCH_TARGETS, null, WINDOW_MS)).isEmpty()
  }

  /**
   * Backing out of the picker has to stop the search, and nothing in this loop suspends.
   *
   * `withContext(Dispatchers.IO)` does not interrupt a blocking `receive`, and a loop with no
   * suspension point in it never notices that its coroutine was cancelled -- so before the
   * `ensureActive()` this asserts, a user who opened the picker and immediately went back left an
   * IO thread reading datagrams, into a list nobody would ever look at, for the rest of the listen
   * window: three seconds in production, and longer for the unicast fallback that runs one search
   * per remembered device. The socket stays bound for that whole time too, because it is closed by
   * leaving the `use` block.
   *
   * The bound sits between two outcomes that are not close: with the check, cancelling costs one
   * socket poll of 200 ms; without it, this waits out [ABANDONED_WINDOW_MS]. A quarter of the window
   * is a dozen polls. It was a twentieth, two and a half polls, and a busy machine missed that twice
   * in one day over a search that had stopped as it should.
   */
  @Test
  fun `cancelling a search stops the read loop rather than pinning a thread for the whole window`() = runTest {
    val ssdp = start()

    val job = launch(Dispatchers.IO) {
      transport.search(ssdp.endpoint, RendererDirectory.SEARCH_TARGETS, null, ABANDONED_WINDOW_MS)
    }
    // Wait on a real clock -- `runTest`'s is virtual -- until both M-SEARCHes have arrived at the
    // responder. Cancelling before the loop has started would prove nothing at all.
    withContext(Dispatchers.IO) {
      val giveUp = System.nanoTime() + STARTUP_GRACE_MS * 1_000_000
      while (ssdp.searches.size < RendererDirectory.SEARCH_TARGETS.size && System.nanoTime() < giveUp) {
        Thread.sleep(5)
      }
    }
    assertThat(ssdp.searches).hasSize(RendererDirectory.SEARCH_TARGETS.size)

    val elapsedMs = measureTimeMillis { job.cancelAndJoin() }

    assertThat(elapsedMs).isLessThan(ABANDONED_WINDOW_MS / 4)
  }

  /**
   * `multicastDestinations()` returns the same endpoint once per usable interface, which looks
   * like a bug and is not -- see its own KDoc. What is asserted here is the part that would be a
   * real defect: that every destination is the address the protocol reserves, and that the list
   * is never empty on a host with no usable interface at all.
   */
  @Test
  fun `every multicast destination is the reserved endpoint, and there is always at least one`() {
    val destinations = DatagramSsdpTransport.multicastDestinations()

    assertThat(destinations).isNotEmpty
    assertThat(destinations.map { it.address.hostAddress }.distinct()).containsExactly("239.255.255.250")
    assertThat(destinations.map { it.port }.distinct()).containsExactly(1900)
  }

  private fun start(vararg devices: FakeSsdpResponder.Responder) =
    FakeSsdpResponder(devices.toList()).also { responder = it; it.start() }

  private companion object {
    /** Long enough for a loopback round trip, short enough that ten of these are not a minute. */
    const val WINDOW_MS = 500L

    /**
     * The listen window of the search the cancellation test abandons. Long enough that waiting it
     * out is unmistakably different from stopping, and paid only when that test fails.
     */
    const val ABANDONED_WINDOW_MS = 10_000L

    /** How long that test will wait for the loopback round trip before giving up on it. */
    const val STARTUP_GRACE_MS = 10_000L

    /** The `LOCATION` line every generated reply above ends with. */
    const val TAIL = "\r\nLOCATION: http://127.0.0.1:1400/xml/device_description.xml\r\n\r\n"

    /**
     * `DatagramSsdpTransport.MAX_DATAGRAM_BYTES`, which is private to it.
     *
     * Duplicated rather than exposed: making a buffer size public so a test can read it is a
     * worse trade than a constant that, if it ever drifts, makes this test fail loudly -- the
     * clipped reply would then be cut somewhere else and `uuid:clipped` would come back.
     */
    const val RECEIVE_BUFFER_BYTES = 4096
  }
}
