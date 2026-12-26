package io.github.helios57.nitrosonic.waves

import io.github.helios57.nitrosonic.binaural.BinauralProfile
import io.github.helios57.nitrosonic.binaural.ProfileTimeline
import kotlinx.coroutines.flow.MutableStateFlow

/** Records what the screens asked of the generator, and plays nothing. */
class FakePlayback : BinauralPlayback {
  override val status = MutableStateFlow<BinauralStatus>(BinauralStatus.Idle)
  val played = mutableListOf<BinauralProfile>()
  val updated = mutableListOf<BinauralProfile>()
  val volumes = mutableListOf<Double>()
  var stops = 0

  val waited = mutableListOf<Boolean>()

  override fun play(profile: BinauralProfile, afterMusic: Boolean) {
    played += profile
    waited += afterMusic
    status.value = BinauralStatus.Playing(profile, 0.0, ProfileTimeline(profile).at(0.0))
  }

  override fun update(profile: BinauralProfile) {
    updated += profile
  }

  override fun setVolume(volume: Double) {
    volumes += volume
  }

  override fun stop() {
    stops++
    status.value = BinauralStatus.Idle
  }
}
