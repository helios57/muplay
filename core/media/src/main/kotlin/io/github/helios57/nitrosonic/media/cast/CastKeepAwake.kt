package io.github.helios57.nitrosonic.media.cast

import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager
import androidx.media3.common.Player
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * Keeps the processor and the Wi-Fi up while a **speaker** is playing.
 *
 * Playing locally, `ExoPlayer` holds these two locks itself. Casting, nothing on this phone plays,
 * and a phone in a pocket goes to sleep within minutes -- but the speaker still fetches its bytes
 * from this phone, and it is this phone that notices a track has ended and sends the next one.
 *
 * Attached to the player a cast installs, and held only while that one is playing or loading.
 * `WAKE_LOCK` is already in the merged manifest: `media3-exoplayer` declares it.
 */
class CastKeepAwake @Inject constructor(@ApplicationContext context: Context) : Player.Listener {

  private val processor = (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG)
    .apply { setReferenceCounted(false) }

  // Deprecated in favour of the low-latency mode, which applies only while the screen is on -- the
  // opposite of when this is needed. `ExoPlayer` holds the same one.
  @Suppress("DEPRECATION")
  private val wifi = (context.getSystemService(Context.WIFI_SERVICE) as WifiManager)
    .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, TAG)
    .apply { setReferenceCounted(false) }

  private var player: Player? = null

  /** Follows [next] instead of whatever it followed before; `null` lets go. Application thread. */
  fun follow(next: Player?) {
    player?.removeListener(this)
    player = next
    next?.addListener(this)
    update()
  }

  override fun onEvents(player: Player, events: Player.Events) = update()

  // No timeout on the wake lock: an audiobook runs for hours, and every way a cast can end -- a
  // pause, the end of the queue, a speaker that vanished, the hand-back -- arrives here.
  private fun update() {
    val playing = player?.let {
      it.playWhenReady &&
        (it.playbackState == Player.STATE_READY || it.playbackState == Player.STATE_BUFFERING)
    } ?: false
    if (playing) {
      if (!processor.isHeld) processor.acquire()
      if (!wifi.isHeld) wifi.acquire()
    } else {
      if (processor.isHeld) processor.release()
      if (wifi.isHeld) wifi.release()
    }
  }

  companion object {
    /** What `dumpsys power` lists it as. */
    const val TAG: String = "Nitrosonic:Casting"
  }
}
