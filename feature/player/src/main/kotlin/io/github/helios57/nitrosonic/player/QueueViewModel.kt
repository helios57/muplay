package io.github.helios57.nitrosonic.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.helios57.nitrosonic.media.PlaybackConnection
import io.github.helios57.nitrosonic.media.PlaybackState
import io.github.helios57.nitrosonic.media.QueueEditor
import io.github.helios57.nitrosonic.media.QueueSnapshot
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The queue operations [QueueViewModel] needs, abstracted for the reason [PlaybackControls] is --
 * see that interface's header. Both halves of the real thing are unreachable on the JVM:
 * `PlaybackConnection` binds a `MediaController` to the main `Looper`, and [QueueEditor] is built
 * over it.
 *
 * **Primitives, not intentions**, again deliberately: [move] takes the destination index rather
 * than the interface offering `moveUp`/`moveDown`. A coarser seam would push the arithmetic that
 * turns a gesture into a destination into the adapter, where nothing can reach it.
 */
interface QueueControls {

  /** The live queue, as `PlaybackConnection` publishes it. */
  val queue: StateFlow<QueueSnapshot>

  /** What is playing, for how much of it is left. */
  val playback: StateFlow<PlaybackState>

  /** Connects to the session if it is not connected yet. Idempotent. */
  suspend fun connect()

  suspend fun jumpTo(index: Int)

  suspend fun remove(index: Int)

  /** Moves the item at [from] so that it ends up at [to]. */
  suspend fun move(from: Int, to: Int)

  /** Puts what comes after the playing track into another order. */
  suspend fun shuffleNext()

  /** Takes out everything but the playing track. */
  suspend fun clear()
}

/**
 * Drives the queue screen.
 *
 * It holds no queue of its own: the timeline in the media session **is** the queue, so every edit
 * goes to the player and the screen redraws from what the player then reports. A view model that
 * kept its own list would be a second answer to "what plays next", and the one the car, the watch
 * and the lock screen use is the player's.
 */
@HiltViewModel
class QueueViewModel(private val controls: QueueControls) : ViewModel() {

  @Inject
  constructor(connection: PlaybackConnection, editor: QueueEditor) : this(
    object : QueueControls {
      override val queue: StateFlow<QueueSnapshot> = connection.queue

      override val playback: StateFlow<PlaybackState> = connection.state

      override suspend fun connect() {
        connection.controller()
      }

      override suspend fun jumpTo(index: Int) = editor.jumpTo(index)

      override suspend fun remove(index: Int) = editor.remove(index)

      override suspend fun move(from: Int, to: Int) = editor.move(from, to)

      override suspend fun shuffleNext() = editor.shuffleNext()

      override suspend fun clear() = editor.clear()
    },
  )

  // The position moves four times a second and what is said about it once a minute, so the rows are
  // built when the sentence changes and not when the position does.
  private val timeLeft = combine(controls.queue, controls.playback, ::timeLeft).distinctUntilChanged()

  val uiState: StateFlow<QueueUiState> =
    combine(controls.queue, timeLeft, ::queueUiState).stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
      initialValue = QueueUiState.Empty,
    )

  init {
    // Without this the screen renders an empty queue forever while audio is audibly playing --
    // the same defect, for the same reason, as `PlayerViewModel`'s own `connect`.
    viewModelScope.launch { controls.connect() }
  }

  fun jumpTo(index: Int) {
    viewModelScope.launch { controls.jumpTo(index) }
  }

  fun remove(index: Int) {
    viewModelScope.launch { controls.remove(index) }
  }

  fun move(from: Int, to: Int) {
    viewModelScope.launch { controls.move(from, to) }
  }

  fun shuffleNext() {
    viewModelScope.launch { controls.shuffleNext() }
  }

  fun clear() {
    viewModelScope.launch { controls.clear() }
  }

  private companion object {
    const val STOP_TIMEOUT_MILLIS = 5_000L
  }
}
