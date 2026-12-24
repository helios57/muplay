package io.github.helios57.nitrosonic.player

import io.github.helios57.nitrosonic.media.PlaybackState
import io.github.helios57.nitrosonic.media.QueueItem
import io.github.helios57.nitrosonic.media.QueueSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * [QueueViewModel]'s own logic, on the JVM, reachable through the [QueueControls] seam for the
 * reason [PlaybackControls] exists -- see that interface's header. `PlaybackConnection` binds a
 * `MediaController` to the main `Looper` and `QueueEditor` needs one, so neither can be built here,
 * and this project bans mock frameworks.
 *
 * The seam is primitives again: `move(from, to)` rather than `moveUp(index)`, so that where a row
 * goes is decided in `QueueRow.moves` and `slotFor`, where a test can see it, and not in the
 * adapter, where nothing can.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class QueueViewModelTest {

  private class FakeQueueControls : QueueControls {
    val calls = mutableListOf<String>()

    private val published = MutableStateFlow(QueueSnapshot.EMPTY)
    override val queue: StateFlow<QueueSnapshot> = published
    override val playback = MutableStateFlow(PlaybackState.NOTHING_PLAYING)

    fun publish(snapshot: QueueSnapshot) {
      published.value = snapshot
    }

    override suspend fun connect() {
      calls += "connect"
    }

    override suspend fun jumpTo(index: Int) {
      calls += "jumpTo($index)"
    }

    override suspend fun remove(index: Int) {
      calls += "remove($index)"
    }

    override suspend fun move(from: Int, to: Int) {
      calls += "move($from, $to)"
    }

    override suspend fun shuffleNext() {
      calls += "shuffleNext"
    }

    override suspend fun clear() {
      calls += "clear"
    }
  }

  private val dispatcher = StandardTestDispatcher()

  @BeforeEach
  fun setUp() = Dispatchers.setMain(dispatcher)

  @AfterEach
  fun tearDown() = Dispatchers.resetMain()

  private fun snapshotOf(currentIndex: Int, vararg titles: String) = QueueSnapshot(
    items = titles.map { QueueItem(mediaId = "id-$it", title = it, artist = "Test Artist") },
    currentIndex = currentIndex,
  )

  /** `stateIn(WhileSubscribed(..))` produces nothing without a collector; see `PlayerViewModelTest`. */
  private fun TestScope.warm(controls: FakeQueueControls): QueueViewModel {
    val viewModel = QueueViewModel(controls)
    backgroundScope.launch { viewModel.uiState.collect {} }
    return viewModel
  }

  @Test
  fun `an unconnected screen shows an empty queue rather than nothing at all`() = runTest(dispatcher) {
    val viewModel = warm(FakeQueueControls())
    advanceUntilIdle()

    assertThat(viewModel.uiState.value).isEqualTo(QueueUiState.Empty)
  }

  @Test
  fun `constructing the view model connects to the session`() = runTest(dispatcher) {
    val controls = FakeQueueControls()
    warm(controls)
    advanceUntilIdle()

    assertThat(controls.calls).containsExactly("connect")
  }

  @Test
  fun `the screen renders whatever the connection reports about the queue`() = runTest(dispatcher) {
    val controls = FakeQueueControls()
    val viewModel = warm(controls)

    controls.publish(snapshotOf(1, "First", "Second"))
    advanceUntilIdle()
    val rows = (viewModel.uiState.value as QueueUiState.Content).rows
    assertThat(rows.map { it.title }).containsExactly("First", "Second")
    assertThat(rows.map { it.isCurrent }).containsExactly(false, true)

    // A second, disjoint observation: a `uiState` that latched onto the first snapshot passes
    // the assertion above and fails this one.
    controls.publish(snapshotOf(0, "Third"))
    advanceUntilIdle()
    assertThat((viewModel.uiState.value as QueueUiState.Content).rows.map { it.title })
      .containsExactly("Third")
  }

  @Test
  fun `tapping a row plays that row`() = runTest(dispatcher) {
    val controls = FakeQueueControls()
    val viewModel = warm(controls)
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.jumpTo(2)
    advanceUntilIdle()

    assertThat(controls.calls).containsExactly("jumpTo(2)")
  }

  @Test
  fun `removing a row removes that row`() = runTest(dispatcher) {
    val controls = FakeQueueControls()
    val viewModel = warm(controls)
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.remove(3)
    advanceUntilIdle()

    assertThat(controls.calls).containsExactly("remove(3)")
  }

  /** Media3's `moveMediaItem(from, to)`: the second is the place the item ends up at. */
  @Test
  fun `a move says which row and where it goes`() = runTest(dispatcher) {
    val controls = FakeQueueControls()
    val viewModel = warm(controls)
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.move(3, 1)
    advanceUntilIdle()

    assertThat(controls.calls).containsExactly("move(3, 1)")
  }

  @Test
  fun `the two edits of the whole queue reach the queue`() = runTest(dispatcher) {
    val controls = FakeQueueControls()
    val viewModel = warm(controls)
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.shuffleNext()
    advanceUntilIdle()
    assertThat(controls.calls).containsExactly("shuffleNext")

    viewModel.clear()
    advanceUntilIdle()
    assertThat(controls.calls).containsExactly("shuffleNext", "clear")
  }

  @Test
  fun `the time that is left follows the position`() = runTest(dispatcher) {
    val controls = FakeQueueControls()
    val viewModel = warm(controls)
    controls.publish(
      QueueSnapshot(listOf(QueueItem("a", "A", null, durationMs = 600_000L)), currentIndex = 0),
    )
    advanceUntilIdle()
    assertThat((viewModel.uiState.value as QueueUiState.Content).timeLeft).isEqualTo("10 min left")

    controls.playback.value = PlaybackState.NOTHING_PLAYING.copy(mediaId = "a", positionMs = 240_000L)
    advanceUntilIdle()
    assertThat((viewModel.uiState.value as QueueUiState.Content).timeLeft).isEqualTo("6 min left")
  }
}
