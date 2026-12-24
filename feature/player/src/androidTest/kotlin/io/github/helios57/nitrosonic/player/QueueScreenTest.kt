package io.github.helios57.nitrosonic.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.designsystem.component.BACK_LABEL
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.media.QueueItem
import io.github.helios57.nitrosonic.media.QueueSnapshot
import kotlin.math.sign
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The queue screen, composed for real against a [QueueUiState] built by hand.
 *
 * `QueueUiStateTest` already holds every *decision* this screen renders -- which row is current,
 * where a row can go -- so nothing here re-asserts those from the state's side. What is only
 * observable on a device is that each control in a row is wired to **its own row's** index, and what
 * a finger does to the list.
 */
@RunWith(AndroidJUnit4::class)
class QueueScreenTest {

  @get:Rule
  val composeRule = createComposeRule()

  private val actions = mutableListOf<String>()

  private val threeTracks = QueueSnapshot(
    items = listOf(
      QueueItem(mediaId = "id-1", title = "First Fixture", artist = "Fixture Artist"),
      QueueItem(mediaId = "id-2", title = "Second Fixture", artist = null),
      QueueItem(mediaId = "id-3", title = "Third Fixture", artist = "Fixture Artist"),
    ),
    currentIndex = 1,
  )

  /** What the screen shows. A test may change it under the screen's hands. */
  private var uiState by mutableStateOf<QueueUiState>(QueueUiState.Empty)

  private fun show(snapshot: QueueSnapshot, timeLeft: String? = null) {
    uiState = queueUiState(snapshot, timeLeft)
    composeRule.setContent {
      QueueScreen(
        uiState = uiState,
        onBack = { actions += "back" },
        onPlay = { actions += "play($it)" },
        onRemove = { actions += "remove($it)" },
        onMove = { from, to -> actions += "move($from, $to)" },
        onShuffleNext = { actions += "shuffleNext" },
        onClear = { actions += "clear" },
      )
    }
  }

  private fun handle(row: Int) = composeRule.onAllNodesWithContentDescription(DRAG_LABEL)[row]

  /** From one row to the next, in pixels. */
  private fun pitch(): Float = topOf("Second Fixture") - topOf("First Fixture")

  private fun topOf(title: String): Float =
    composeRule.onNodeWithText(title).fetchSemanticsNode().positionInRoot.y

  private fun titlesFromTheTop(): List<String> =
    listOf("First Fixture", "Second Fixture", "Third Fixture").sortedBy(::topOf)

  /** A finger that goes down here and travels [by], slowly enough to be a drag. It stays down. */
  private fun TouchInjectionScope.drag(by: Float) {
    down(center)
    // The first few pixels only say that this is a drag.
    moveBy(Offset(0f, viewConfiguration.touchSlop * sign(by)))
    repeat(DRAG_STEPS) { moveBy(Offset(0f, by / DRAG_STEPS)) }
  }

  @Test
  fun anEmptyQueueSaysSoRatherThanDrawingAnEmptyList() {
    show(QueueSnapshot.EMPTY)

    composeRule.onNodeWithText(QUEUE_TITLE).assertIsDisplayed()
    composeRule.onNodeWithText(EMPTY_QUEUE_LABEL).assertIsDisplayed()
  }

  @Test
  fun everyQueuedTrackIsListed() {
    show(threeTracks)

    composeRule.onNodeWithText("First Fixture").assertIsDisplayed()
    composeRule.onNodeWithText("Second Fixture").assertIsDisplayed()
    composeRule.onNodeWithText("Third Fixture").assertIsDisplayed()
    composeRule.onNodeWithText(EMPTY_QUEUE_LABEL).assertDoesNotExist()
  }

  /**
   * The rows are drawn in queue order, checked by y coordinate rather than by all three being
   * somewhere on screen -- a list rendered backwards satisfies every "is it displayed" assertion
   * above, and a queue drawn backwards is a queue that plays in the wrong order.
   */
  @Test
  fun theRowsAreDrawnInQueueOrder() {
    show(threeTracks)

    val tops = listOf("First Fixture", "Second Fixture", "Third Fixture").map { text ->
      composeRule.onNodeWithText(text).fetchSemanticsNode().positionInRoot.y
    }
    assertThat(tops).isSorted()
  }

  @Test
  fun aScreenReaderHearsWhichRowIsPlaying() {
    show(threeTracks)

    val playing = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, CURRENT_ROW_STATE)
    composeRule.onNodeWithText("Second Fixture").assert(playing)
    composeRule.onAllNodes(playing).assertCountEquals(1)
  }

  @Test
  fun tappingARowPlaysThatRowAndNotAnother() {
    show(threeTracks)

    composeRule.onNodeWithText("Third Fixture").performClick()

    assertThat(actions).containsExactly("play(2)")
  }

  @Test
  fun removingARowRemovesThatRowAndNotAnother() {
    show(threeTracks)

    composeRule.onAllNodesWithContentDescription(REMOVE_LABEL)[1].performClick()

    assertThat(actions).containsExactly("remove(1)")
  }

  @Test
  fun theHeaderLeadsBack() {
    show(threeTracks)

    composeRule.onNodeWithContentDescription(BACK_LABEL).performClick()

    assertThat(actions).containsExactly("back")
  }

  // ---- Moving a row -------------------------------------------------------------------------------

  /** The player hears of it once, when the finger lifts, and not at every row it passes. */
  @Test
  fun draggingARowMovesItOnceWhenItIsLetGo() {
    show(threeTracks)
    val pitch = pitch()

    handle(0).performTouchInput { drag(by = 1.8f * pitch) }

    // Already where it would land, and nobody told yet.
    assertThat(titlesFromTheTop()).containsExactly("Second Fixture", "Third Fixture", "First Fixture")
    assertThat(actions).isEmpty()

    composeRule.onRoot().performTouchInput { up() }
    composeRule.waitForIdle()
    assertThat(actions).containsExactly("move(0, 2)")
  }

  @Test
  fun aRowCanBeDraggedUpAsWellAsDown() {
    show(threeTracks)
    val pitch = pitch()

    handle(2).performTouchInput {
      drag(by = -0.8f * pitch)
      up()
    }

    composeRule.waitForIdle()
    assertThat(actions).containsExactly("move(2, 1)")
  }

  /** The list shows the new order until the player has it, instead of the old one for a moment. */
  @Test
  fun aRowThatWasLetGoStaysThereWhenThePlayerAgrees() {
    show(threeTracks)
    val pitch = pitch()
    handle(0).performTouchInput {
      drag(by = 0.8f * pitch)
      up()
    }

    val moved = threeTracks.items.toMutableList().apply { add(1, removeAt(0)) }
    uiState = queueUiState(QueueSnapshot(moved, currentIndex = 0), timeLeft = null)

    composeRule.waitForIdle()
    assertThat(titlesFromTheTop()).containsExactly("Second Fixture", "First Fixture", "Third Fixture")
  }

  /** The queue can be replaced by another one just then, or have been cast away. */
  @Test
  fun aRowThePlayerDidNotMoveGoesBackToWhereItWas() {
    show(threeTracks)
    val pitch = pitch()

    handle(0).performTouchInput {
      drag(by = 0.8f * pitch)
      up()
    }

    composeRule.waitForIdle()
    assertThat(titlesFromTheTop()).containsExactly("Second Fixture", "First Fixture", "Third Fixture")
    composeRule.mainClock.advanceTimeBy(LONGER_THAN_AN_ANSWER_MILLIS)
    assertThat(titlesFromTheTop()).containsExactly("First Fixture", "Second Fixture", "Third Fixture")
    assertThat(actions).containsExactly("move(0, 1)")
  }

  @Test
  fun aRowPutBackWhereItWasMovesNothing() {
    show(threeTracks)
    val pitch = pitch()

    handle(0).performTouchInput {
      drag(by = 0.8f * pitch)
      moveBy(Offset(0f, -0.8f * pitch))
      up()
    }

    composeRule.waitForIdle()
    assertThat(actions).isEmpty()
  }

  /**
   * A row is taken out of the queue while a finger holds another: the two numbers of the drag would
   * now mean other tracks. The drag ends, and lifting the finger moves nothing.
   */
  @Test
  fun aQueueThatChangesUnderADragEndsIt() {
    show(threeTracks)
    val pitch = pitch()
    handle(0).performTouchInput { drag(by = 0.8f * pitch) }

    uiState = queueUiState(QueueSnapshot(threeTracks.items.dropLast(1), currentIndex = 1), timeLeft = null)
    composeRule.waitForIdle()
    composeRule.onRoot().performTouchInput {
      moveBy(Offset(0f, 5f))
      up()
    }

    composeRule.waitForIdle()
    assertThat(actions).isEmpty()
    assertThat(topOf("First Fixture")).isLessThan(topOf("Second Fixture"))
  }

  /** Not a change of the queue: the next song began, and the rows are the ones they were. */
  @Test
  fun aSongThatEndsUnderADragDoesNotEndIt() {
    show(threeTracks)
    val pitch = pitch()
    handle(0).performTouchInput { drag(by = 0.8f * pitch) }

    uiState = queueUiState(threeTracks.copy(currentIndex = 2), timeLeft = null)
    composeRule.waitForIdle()
    composeRule.onRoot().performTouchInput { up() }

    composeRule.waitForIdle()
    assertThat(actions).containsExactly("move(0, 1)")
  }

  /** The end of a long queue can be reached without letting go. */
  @Test
  fun aRowHeldAtTheEdgeRunsTheListToItsEnd() {
    val many = List(60) { QueueItem(mediaId = "id-$it", title = "Fixture $it", artist = null) }
    show(QueueSnapshot(many, currentIndex = 0))
    val screen = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
    val handle = handle(1).fetchSemanticsNode().boundsInRoot

    handle(1).performTouchInput { drag(by = screen.bottom - handle.center.y) }
    composeRule.waitUntil(LONG_WAIT_MILLIS) {
      composeRule.onAllNodesWithText("Fixture 59").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithText("Fixture 1").assertIsDisplayed()
    composeRule.onRoot().performTouchInput { up() }

    composeRule.waitForIdle()
    assertThat(actions).containsExactly("move(1, 59)")
  }

  /** Without a finger that sees where it goes: the row's own actions, by their names. */
  @Test
  fun aScreenReaderCanMoveARowUpAndDownAndToTheTop() {
    show(threeTracks)

    fun act(title: String, label: String) {
      val row = composeRule.onNodeWithText(title).fetchSemanticsNode()
      composeRule.runOnUiThread {
        row.config[SemanticsActions.CustomActions].single { it.label == label }.action()
      }
    }
    act("Second Fixture", MOVE_UP_LABEL)
    act("Second Fixture", MOVE_DOWN_LABEL)
    act("Third Fixture", MOVE_TO_TOP_LABEL)

    assertThat(actions).containsExactly("move(1, 0)", "move(1, 2)", "move(2, 0)")
  }

  /** The row, the cross and the handle lie side by side, each as large as a finger. */
  @Test
  fun theCrossAndTheHandleAreTwoTargets() {
    show(threeTracks)

    val remove = composeRule.onAllNodesWithContentDescription(REMOVE_LABEL)[0]
      .fetchSemanticsNode().touchBoundsInRoot
    val handle = handle(0).fetchSemanticsNode().boundsInRoot
    val row = composeRule.onNodeWithText("First Fixture").fetchSemanticsNode().boundsInRoot
    assertThat(row.right).isLessThanOrEqualTo(remove.left)
    // What the test finds is the icon; the handle is a 48dp square around it.
    val half = with(composeRule.density) { NitrosonicSpacing.minTouchTarget.toPx() } / 2
    assertThat(handle.center.x - half).isGreaterThanOrEqualTo(remove.right - 1f)
  }

  // ---- The whole queue ----------------------------------------------------------------------------

  @Test
  fun clearingAndShufflingAreInTheMenu() {
    show(threeTracks.copy(currentIndex = 0))

    composeRule.onNodeWithText(CLEAR_QUEUE_LABEL).assertDoesNotExist()
    composeRule.onNodeWithContentDescription(QUEUE_ACTIONS_LABEL).performClick()
    composeRule.onNodeWithText(SHUFFLE_NEXT_LABEL).performClick()
    composeRule.onNodeWithContentDescription(QUEUE_ACTIONS_LABEL).performClick()
    composeRule.onNodeWithText(CLEAR_QUEUE_LABEL).performClick()

    assertThat(actions).containsExactly("shuffleNext", "clear")
  }

  @Test
  fun whatWouldDoNothingIsNotOffered() {
    show(QueueSnapshot(threeTracks.items.take(1), currentIndex = 0))

    composeRule.onNodeWithContentDescription(QUEUE_ACTIONS_LABEL).performClick()

    composeRule.onNodeWithText(SHUFFLE_NEXT_LABEL).assertIsNotEnabled()
    composeRule.onNodeWithText(CLEAR_QUEUE_LABEL).assertIsNotEnabled()
  }

  @Test
  fun anEmptyQueueHasNoMenu() {
    show(QueueSnapshot.EMPTY)

    composeRule.onNodeWithContentDescription(QUEUE_ACTIONS_LABEL).assertDoesNotExist()
  }

  @Test
  fun theTimeThatIsLeftStandsBesideTheCount() {
    show(threeTracks, timeLeft = "12 min left")

    composeRule.onNodeWithText("2 of 3").assertIsDisplayed()
    composeRule.onNodeWithText("12 min left").assertIsDisplayed()
  }

  /**
   * A row without an artist is a row of one line, and it is the one that can fall under the minimum
   * touch target -- `assertHeightIsAtLeast` on the node itself, which this repository has measured
   * going honestly red at 32.38dp on the cast picker's speaker row.
   */
  @Test
  fun aOneLineRowIsStillBigEnoughToHit() {
    show(threeTracks)

    composeRule.onNodeWithText("Second Fixture")
      .assertHeightIsAtLeast(NitrosonicSpacing.minTouchTarget)
  }

  /**
   * The header counts, and it counts on the screen rather than only in `QueueUiStateTest`.
   *
   * What is only observable here is that the sentence the state computes is the sentence the screen
   * draws -- a header wired to `rows.size` alone, or to a string built somewhere else, passes every
   * assertion on the state's side.
   */
  @Test
  fun theHeaderSaysWhereInTheQueuePlaybackIs() {
    show(threeTracks)

    composeRule.onNodeWithText("2 of 3").assertIsDisplayed()
  }

  /** An empty queue has no position and no count worth reading; the message below says it all. */
  @Test
  fun anEmptyQueueDrawsNoCountAtAll() {
    show(QueueSnapshot.EMPTY)

    composeRule.onAllNodesWithText("0 tracks").assertCountEquals(0)
    composeRule.onAllNodesWithText("0 of 0").assertCountEquals(0)
  }

  /**
   * The **Hilt-bound** entry point over a real [QueueViewModel] -- the hop `QueueViewModelTest`
   * stops before and every case above starts after: `uiState` out of the view model, into the
   * stateless overload, and each control back into a view-model method.
   */
  @Test
  fun theHiltBoundScreenFollowsItsViewModelAndItsControlsReachItAgain() {
    val controls = RecordingQueueControls()
    // Built here and not inside `setContent`: lint's `ViewModelConstructorInComposable` is right
    // about production code and this is the one place the rule does not apply, so the construction
    // moves out of the composition rather than the check being suppressed. `PlayerScreenTest` does
    // the same for the same reason.
    val viewModel = QueueViewModel(controls)
    composeRule.setContent { QueueScreen(onBack = {}, viewModel = viewModel) }

    composeRule.onNodeWithText(EMPTY_QUEUE_LABEL).assertIsDisplayed()

    controls.publish(threeTracks)
    composeRule.waitUntil(WAIT_MILLIS) {
      composeRule.onAllNodesWithText("Third Fixture").fetchSemanticsNodes().isNotEmpty()
    }

    // The view model connects on construction, so that call is already recorded; clearing here
    // keeps the assertion below about the tap and nothing else.
    assertThat(controls.calls).containsExactly("connect")
    controls.calls.clear()

    composeRule.onNodeWithText("Third Fixture").performClick()
    composeRule.waitUntil(WAIT_MILLIS) { controls.calls.isNotEmpty() }
    assertThat(controls.calls).containsExactly("jumpTo(2)")

    composeRule.onNodeWithContentDescription(QUEUE_ACTIONS_LABEL).performClick()
    composeRule.onNodeWithText(CLEAR_QUEUE_LABEL).performClick()
    composeRule.waitUntil(WAIT_MILLIS) { controls.calls.size == 2 }
    assertThat(controls.calls).containsExactly("jumpTo(2)", "clear")
  }

  private companion object {
    /** Long enough for a `viewModelScope` round trip on a loaded emulator, short enough to fail. */
    const val WAIT_MILLIS = 5_000L

    /** For sixty rows to run past. */
    const val LONG_WAIT_MILLIS = 20_000L

    const val DRAG_STEPS = 10

    /** Of the test's clock: twice what a drop waits for the player. */
    const val LONGER_THAN_AN_ANSWER_MILLIS = 2_000L
  }
}
