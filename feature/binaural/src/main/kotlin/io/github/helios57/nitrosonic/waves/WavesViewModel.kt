package io.github.helios57.nitrosonic.waves

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.helios57.nitrosonic.binaural.BinauralProfile
import io.github.helios57.nitrosonic.binaural.ProfileLibrary
import io.github.helios57.nitrosonic.binaural.ProfileOrigin
import io.github.helios57.nitrosonic.binaural.ProfileTimeline
import io.github.helios57.nitrosonic.binaural.TimelineSample
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ProfileRow(
  val id: String,
  val name: String,
  val summary: String,
  val detail: String,
  val edited: Boolean,
  val playing: Boolean,
)

data class NowPlaying(
  val id: String,
  val name: String,
  val profile: BinauralProfile,
  val sample: TimelineSample,
  val positionSeconds: Double,
  val stopping: Boolean,
  val waiting: Boolean = false,
) {
  val headline: String
    get() = when {
      waiting -> WAITING_TEXT
      stopping -> "Stopping…"
      else -> beat
    }
  val beat: String get() = "${sample.band.label} · ${formatHz(sample.beatHz)} Hz"
  val tones: String get() = leftRightText(sample.carrierHz, sample.beatHz)
  val clock: String get() = "${formatClock(positionSeconds)} of ${formatClock(profile.totalSeconds)}"
  val progress: Float
    get() = (positionSeconds / profile.totalSeconds).coerceIn(0.0, 1.0).toFloat()
}

data class WavesUiState(
  val safetyAcknowledged: Boolean = true,
  val programs: List<ProfileRow> = emptyList(),
  val tones: List<ProfileRow> = emptyList(),
  val yours: List<ProfileRow> = emptyList(),
  val current: NowPlaying? = null,
  val volume: Double = 1.0,
  val volumeCap: Double = 1.0,
  val afterMusic: Boolean = false,
  val childLimit: Boolean = false,
)

@HiltViewModel
class WavesViewModel @Inject constructor(
  private val library: ProfileLibrary,
  private val playback: BinauralPlayback,
) : ViewModel() {

  /**
   * Everything that changes only when the listener does something. Apart from the clock, which moves
   * four times a second all night, so that a tick does not build every row and its text again.
   */
  private val lists = combine(
    library.document,
    playback.status.map { it.currentProfile?.id }.distinctUntilChanged(),
  ) { doc, playingId ->
    fun row(entry: io.github.helios57.nitrosonic.binaural.ProfileEntry) = ProfileRow(
      id = entry.profile.id, name = entry.profile.name,
      summary = summaryOf(entry.profile), detail = detailOf(entry.profile),
      edited = entry.origin == ProfileOrigin.EDITED, playing = entry.profile.id == playingId,
    )
    val (own, shipped) = doc.entries.partition { it.origin == ProfileOrigin.CUSTOM }
    WavesUiState(
      safetyAcknowledged = doc.safetyAcknowledged,
      programs = shipped.filterNot { it.profile.isStatic }.map(::row),
      tones = shipped.filter { it.profile.isStatic }.map(::row),
      yours = own.map(::row),
      volume = doc.volume,
      volumeCap = doc.volumeCap,
      afterMusic = doc.afterMusic,
      childLimit = doc.childLimit,
    )
  }

  /** Kept up to date while the screen is open. The tones play on without it. */
  val uiState: StateFlow<WavesUiState> = combine(lists, playback.status) { lists, status ->
    lists.copy(
      current = when (status) {
        BinauralStatus.Idle -> null
        is BinauralStatus.Waiting -> status.profile.let {
          NowPlaying(it.id, it.name, it, ProfileTimeline(it).at(0.0), 0.0, stopping = false, waiting = true)
        }
        is BinauralStatus.Playing -> status.profile.let {
          NowPlaying(it.id, it.name, it, status.sample, status.positionSeconds, status.stopping)
        }
      },
    )
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), WavesUiState())

  init {
    viewModelScope.launch {
      library.load()
      playback.setVolume(library.document.value.volume)
    }
  }

  fun play(id: String) {
    val doc = library.document.value
    doc.find(id)?.let { playback.play(it.profile, afterMusic = doc.afterMusic) }
  }

  fun stop() = playback.stop()

  fun acknowledgeSafety() {
    viewModelScope.launch { library.acknowledgeSafety() }
  }

  /** While the slider moves: the sound follows at once, nothing is written. */
  fun previewVolume(volume: Double) = playback.setVolume(volume.coerceAtMost(library.document.value.volumeCap))

  /** When the slider is let go: remembered for next time. */
  fun setVolume(volume: Double) {
    previewVolume(volume)
    viewModelScope.launch { library.setMasterVolume(volume) }
  }

  fun setAfterMusic(on: Boolean) {
    viewModelScope.launch { library.setAfterMusic(on) }
  }

  /** Also for what is sounding right now. */
  fun setChildLimit(on: Boolean) {
    viewModelScope.launch {
      library.setChildLimit(on)
      playback.setVolume(library.document.value.volume)
    }
  }

  /** A new profile of the listener's own, steady alpha for half an hour, returned to be edited. */
  fun create(onCreated: (String) -> Unit) {
    viewModelScope.launch {
      val existing = library.document.value.entries.map { it.profile.name }.toSet()
      val name = generateSequence(1) { it + 1 }.map { if (it == 1) "My profile" else "My profile $it" }
        .first { it !in existing }
      val profile = BinauralProfile.static(
        id = "custom-" + UUID.randomUUID(), name = name, beatHz = 10.0, carrierHz = 200.0,
        durationSeconds = 30 * 60.0,
      )
      library.save(profile)
      onCreated(profile.id)
    }
  }

  private companion object {
    const val STOP_TIMEOUT_MILLIS = 5_000L
  }
}
