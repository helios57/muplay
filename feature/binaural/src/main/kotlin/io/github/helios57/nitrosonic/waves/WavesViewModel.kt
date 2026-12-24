package io.github.helios57.nitrosonic.waves

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.helios57.nitrosonic.binaural.BinauralProfile
import io.github.helios57.nitrosonic.binaural.ProfileLibrary
import io.github.helios57.nitrosonic.binaural.ProfileOrigin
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
) {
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
    playback.status.map { (it as? BinauralStatus.Playing)?.profile?.id }.distinctUntilChanged(),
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
      volume = doc.masterVolume,
    )
  }

  /** Kept up to date while the screen is open. The tones play on without it. */
  val uiState: StateFlow<WavesUiState> = combine(lists, playback.status) { lists, status ->
    lists.copy(
      current = (status as? BinauralStatus.Playing)?.let {
        NowPlaying(it.profile.id, it.profile.name, it.profile, it.sample, it.positionSeconds, it.stopping)
      },
    )
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), WavesUiState())

  init {
    viewModelScope.launch {
      library.load()
      playback.setVolume(library.document.value.masterVolume)
    }
  }

  fun play(id: String) {
    library.document.value.find(id)?.let { playback.play(it.profile) }
  }

  fun stop() = playback.stop()

  fun acknowledgeSafety() {
    viewModelScope.launch { library.acknowledgeSafety() }
  }

  /** While the slider moves: the sound follows at once, nothing is written. */
  fun previewVolume(volume: Double) = playback.setVolume(volume)

  /** When the slider is let go: remembered for next time. */
  fun setVolume(volume: Double) {
    playback.setVolume(volume)
    viewModelScope.launch { library.setMasterVolume(volume) }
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
