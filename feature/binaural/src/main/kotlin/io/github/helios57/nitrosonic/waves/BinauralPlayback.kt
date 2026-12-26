package io.github.helios57.nitrosonic.waves

import io.github.helios57.nitrosonic.binaural.BinauralProfile
import io.github.helios57.nitrosonic.binaural.TimelineSample
import kotlinx.coroutines.flow.StateFlow

/** What the generator is doing, as the screens and the notification show it. */
sealed interface BinauralStatus {
  data object Idle : BinauralStatus

  /** Silent, until the music that is playing on this phone has stopped. */
  data class Waiting(val profile: BinauralProfile) : BinauralStatus

  data class Playing(
    val profile: BinauralProfile,
    val positionSeconds: Double,
    val sample: TimelineSample,
    val stopping: Boolean = false,
  ) : BinauralStatus
}

/** The profile that sounds, or is about to. */
val BinauralStatus.currentProfile: BinauralProfile?
  get() = when (this) {
    BinauralStatus.Idle -> null
    is BinauralStatus.Waiting -> profile
    is BinauralStatus.Playing -> profile
  }

/**
 * The seam between the screens and the sound. [BinauralPlayer] is the one implementation; the
 * view models take this interface so their rules can be held on the JVM tier without an
 * `AudioTrack`.
 */
interface BinauralPlayback {
  val status: StateFlow<BinauralStatus>

  /**
   * Starts [profile] from its beginning, replacing whatever was sounding. With [afterMusic] and
   * music playing on this phone, it stays silent until that has stopped.
   */
  fun play(profile: BinauralProfile, afterMusic: Boolean = false)

  /** Applies an edit to the profile that is playing, without restarting it. Ignored otherwise. */
  fun update(profile: BinauralProfile)

  /** The listener's volume for the tones, 0 to 1, applied at once and smoothly. */
  fun setVolume(volume: Double)

  /** Fades out and stops. */
  fun stop()
}
