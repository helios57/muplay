package io.github.helios57.nitrosonic.player

import io.github.helios57.nitrosonic.media.QueueEdit
import io.github.helios57.nitrosonic.media.QueueUndo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * What a queue edit is reported as.
 *
 * Every assertion here is on the **literal sentence**, which is deliberate and is the exception to
 * this project's rule against retyping a production string into a test. That rule is about tests
 * that *find* a control by name, where a retyped copy goes on matching after the screen stops
 * saying it. This suite is not looking for anything: the words are the behaviour, and a test that
 * asserted `queueEditMessage(..) == queueAddedLabel(..)` would pass for any wording at all,
 * including none.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class QueueFeedbackTest {

  private class FakeQueueHistory : QueueHistory {
    override val edits = MutableSharedFlow<QueueEdit>(extraBufferCapacity = 4)
    val undone = mutableListOf<QueueUndo>()

    override suspend fun undo(undo: QueueUndo) {
      undone += undo
    }
  }

  private val undo = QueueUndo(before = listOf("a", "b"), takenAt = listOf(1..1))

  @BeforeEach
  fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

  @AfterEach
  fun tearDown() = Dispatchers.resetMain()

  @Test
  fun `one appended track is reported without a count`() {
    assertThat(queueEditMessage(QueueEdit.Appended(1))).isEqualTo("Added to the queue")
  }

  @Test
  fun `an appended album is reported with the number of tracks it added`() {
    assertThat(queueEditMessage(QueueEdit.Appended(12)))
      .isEqualTo("Added 12 tracks to the queue")
  }

  @Test
  fun `one track inserted next is reported without a count`() {
    assertThat(queueEditMessage(QueueEdit.InsertedNext(1))).isEqualTo("Playing next")
  }

  @Test
  fun `several tracks inserted next are reported with their number`() {
    assertThat(queueEditMessage(QueueEdit.InsertedNext(3))).isEqualTo("3 tracks playing next")
  }

  @Test
  fun `a book that was not queued is explained`() {
    assertThat(queueEditMessage(QueueEdit.OnlyBooks))
      .isEqualTo("Audiobooks play on their own, not from the queue")
  }

  /**
   * The two edits say different things. Without this the whole mapping could collapse to one
   * sentence and every other assertion here would still pass, since each names only its own arm.
   */
  @Test
  fun `appending and inserting next are not reported as the same thing`() {
    assertThat(queueEditMessage(QueueEdit.Appended(4)))
      .isNotEqualTo(queueEditMessage(QueueEdit.InsertedNext(4)))
  }

  @Test
  fun `a removed row is reported by its title`() {
    assertThat(queueEditMessage(QueueEdit.Removed("Offset Track", undo)))
      .isEqualTo("Removed Offset Track")
  }

  @Test
  fun `clearing is reported with how much of the queue it took`() {
    assertThat(queueEditMessage(QueueEdit.Cleared(1, undo))).isEqualTo("Removed 1 track from the queue")
    assertThat(queueEditMessage(QueueEdit.Cleared(9, undo))).isEqualTo("Removed 9 tracks from the queue")
  }

  @Test
  fun `what took something out can be undone, and what put something in cannot`() {
    assertThat(queueMessage(QueueEdit.Removed("A", undo)).undo).isEqualTo(undo)
    assertThat(queueMessage(QueueEdit.Cleared(2, undo)).undo).isEqualTo(undo)
    assertThat(
      listOf(QueueEdit.Appended(1), QueueEdit.InsertedNext(1), QueueEdit.OnlyBooks).map { queueMessage(it).undo },
    ).containsOnlyNulls()
  }

  @Test
  fun `the undo a message offers is the one that is carried out`() = runTest {
    val history = FakeQueueHistory()

    QueueFeedbackViewModel(history).undo(undo)

    assertThat(history.undone).containsExactly(undo)
  }

  @Test
  fun `the view model reports one message per edit, in order`() = runTest {
    val history = FakeQueueHistory()
    val edits = history.edits
    val viewModel = QueueFeedbackViewModel(history)

    val seen = mutableListOf<QueueMessage>()
    val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
      viewModel.messages.toList(seen)
    }

    edits.emit(QueueEdit.InsertedNext(1))
    edits.emit(QueueEdit.Appended(2))
    collector.cancel()

    assertThat(seen.map { it.text }).containsExactly("Playing next", "Added 2 tracks to the queue")
  }
}
