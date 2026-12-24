package io.github.helios57.nitrosonic.cast.discovery

import io.github.helios57.nitrosonic.model.RememberedRenderer
import java.net.URI

/**
 * A renderer this app can actually control: it has an `AVTransport` service, so
 * `SetAVTransportURI` and `Play` will reach something.
 *
 * Deliberately *not* every device SSDP answered with. A Sonos household answers with a
 * `ZonePlayer`, a `MediaServer` and a `MediaRenderer` from one IP, and a router's UPnP IGD answers
 * too. Putting any of those in the picker means a user chooses one and playback fails at
 * `SetAVTransportURI` with UPnP error 401 -- long after they made the choice, and with no way to
 * tell them why. [from] returns `null` for them instead.
 */
data class CastDevice(
  val udn: String,
  /** What a person calls it. See [speakerName]; not always the device's own `friendlyName`. */
  val friendlyName: String,
  val manufacturer: String?,
  val modelName: String?,
  val descriptionUrl: URI,
  val avTransportControlUrl: URI,
  val avTransportScpdUrl: URI?,
  /** `null` when the device has no `RenderingControl` -- the volume control is then absent, not inert. */
  val renderingControlUrl: URI?,
  val isSonos: Boolean,
) {
  companion object {

    /** Sonos has used this UDN prefix on every product since the ZP100. */
    private const val SONOS_UDN_PREFIX = "uuid:RINCON_"

    fun from(root: UpnpDevice, descriptionUrl: URI): CastDevice? {
      // A device with no <UDN> has no identity, and identity is what everything downstream keys
      // on: `RendererDirectory` deduplicates the picker by it, so two anonymous devices on one
      // network collapse into one entry, and `RememberedRenderers` stores it, so whichever of them
      // wins is also what the fallback re-fetches next time. An empty string is not an identity a
      // user could ever have chosen between -- refuse it here rather than hand one out.
      if (root.udn.isEmpty()) return null

      // The renderer may be the root (a generic DLNA device) or nested inside it (Sonos). Search
      // the flattened tree for the first device that carries an AVTransport, whatever its type:
      // a handful of devices advertise AVTransport on a deviceType that is not MediaRenderer:1,
      // and the service is what determines whether casting works.
      //
      // The device and its service are taken in one pass rather than found and then looked up
      // again: a second `?: return null` on a service the search has already proved is there is a
      // branch no test could ever reach.
      val (renderer, avTransport) = root.flatten()
        .firstNotNullOfOrNull { device ->
          device.service(DeviceDescription.SERVICE_AV_TRANSPORT)?.let { device to it }
        }
        ?: return null

      // Identity comes from the ROOT, not from the renderer: its UDN is what SSDP's USN
      // deduplicates on.
      return CastDevice(
        udn = root.udn,
        friendlyName = speakerName(root, renderer),
        manufacturer = root.manufacturer,
        modelName = root.modelName,
        descriptionUrl = descriptionUrl,
        avTransportControlUrl = avTransport.controlUrl,
        avTransportScpdUrl = avTransport.scpdUrl,
        renderingControlUrl = renderer.service(DeviceDescription.SERVICE_RENDERING_CONTROL)?.controlUrl,
        // Two independent signals, because firmware has changed the manufacturer string before
        // ("Sonos, Inc." against "Sonos Inc.") and the RINCON_ prefix has not changed in fifteen
        // years. Task 5 branches on this for three real quirks, so a false negative is not cosmetic.
        isSonos = root.udn.startsWith(SONOS_UDN_PREFIX) ||
          root.manufacturer?.contains("Sonos", ignoreCase = true) == true,
      )
    }
  }
}

/**
 * What a person calls this speaker.
 *
 * `friendlyName` is meant to be that and often is not. A Sonos sends `192.168.1.50 - Sonos One` there
 * and keeps `Küche` in `roomName`; other devices put their address in front of, behind or instead of
 * a name. A picker full of addresses asks its user to know their DHCP leases, so an address is taken
 * out wherever something better exists, and shown only when it is all the device said.
 *
 * The root is asked before the renderer inside it: Sonos names that one "... Media Renderer".
 */
private fun speakerName(root: UpnpDevice, renderer: UpnpDevice): String {
  val said = listOf(root.friendlyName, renderer.friendlyName)
  val candidates = listOf(root.roomName, renderer.roomName) + said.map(::withoutAddress) +
    listOf(root.modelName, renderer.modelName, root.manufacturer) + said
  return candidates.firstOrNull { !it.isNullOrBlank() } ?: NAMELESS
}

private const val NAMELESS = "Speaker"

/** An IPv4 address with an optional port, and the brackets or separators that set it off. */
private val ADDRESS = Regex("""[\s(\[|:,–-]*(?<![\d.])\d{1,3}(?:\.\d{1,3}){3}(?![\d.])(?::\d+)?[\s)\]|:,–-]*""")

private fun withoutAddress(name: String): String = name.replace(ADDRESS, " ").trim()

/**
 * The three fields worth keeping when this device is no longer on the air.
 *
 * This is the **one** place a `CastDevice` becomes a `RememberedRenderer`, and it lives here
 * rather than in `:core:model` for a module reason: naming `CastDevice` from the interface the
 * store implements would drag `:core:cast` into every consumer of `:core:database`. See
 * `RememberedRenderers`' own KDoc.
 */
fun CastDevice.remembered(): RememberedRenderer =
  RememberedRenderer(udn = udn, friendlyName = friendlyName, descriptionUrl = descriptionUrl.toString())
