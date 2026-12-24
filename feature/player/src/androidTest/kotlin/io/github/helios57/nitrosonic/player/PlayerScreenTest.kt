package io.github.helios57.nitrosonic.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.model.SleepTimerRequest
import io.github.helios57.nitrosonic.model.SleepTimerState
import io.github.helios57.nitrosonic.model.SongRating
import io.github.helios57.nitrosonic.media.PlaybackFailure
import io.github.helios57.nitrosonic.media.Repeat
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The full player screen, composed for real on a device against a [PlayerUiState] built by hand.
 *
 * No media session, no Hilt graph, no server: [PlayerScreen]'s stateless overload takes the state
 * and five lambdas, which is what makes this suite fast and hermetic. What it therefore does *not*
 * prove is the hop from `PlayerViewModel.uiState` into that overload — Task 10's end-to-end journey
 * is what closes that, and this file cannot.
 *
 * **Every assertion here is positional or value-bearing, never "it rendered".** A test that asserts
 * three strings are on screen passes just as happily when `title` and `artist` are swapped, which
 * is the exact defect class this project records; the fixtures are pairwise different and the
 * assertions below compare coordinates.
 */
@RunWith(AndroidJUnit4::class)
class PlayerScreenTest {

  @get:Rule
  val composeRule = createComposeRule()

  private val scrubbedTo = mutableListOf<Long>()
  private val actions = mutableListOf<String>()
  private val thumbs = mutableListOf<SongRating>()

  /** Long enough for a `viewModelScope` round trip on a loaded emulator, short enough to fail. */
  private val WAIT_MILLIS = 5_000L

  /** The screen, with every control writing its own word into [actions]. */
  @Composable
  private fun Player(
    uiState: PlayerUiState,
    castDeviceName: String? = null,
    castButton: @Composable () -> Unit = {},
  ) {
    PlayerScreen(
      uiState = uiState,
      onBack = { actions += "back" },
      onPlayPause = { actions += "playPause" },
      onNext = { actions += "next" },
      onPrevious = { actions += "previous" },
      onScrubTo = { scrubbedTo += it },
      onScrubFinished = { actions += "scrubFinished" },
      onRetry = { actions += "retry" },
      onThumb = { thumbs += it },
      onRepeat = { actions += "repeat" },
      onSleepTimer = { actions += "sleepTimer(${it.label})" },
      onOpenQueue = { actions += "openQueue" },
      onOpenAlbum = { actions += "openAlbum($it)" },
      onOpenArtist = { libraryId, artistId -> actions += "openArtist($libraryId, $artistId)" },
      castDeviceName = castDeviceName,
      castButton = castButton,
    )
  }

  private fun show(uiState: PlayerUiState) = composeRule.setContent { Player(uiState) }

  /** [show], plus the two parameters `:app` supplies when casting is in the build. */
  private fun showWithCast(uiState: PlayerUiState, castDeviceName: String?) = composeRule.setContent {
    Player(uiState, castDeviceName) {
      TextButton(onClick = { actions += "cast" }) { Text(CAST_SLOT_LABEL) }
    }
  }

  /** The player in a window of a given size, and with the text as large as somebody set it. */
  private fun showIn(uiState: PlayerUiState, width: Dp, height: Dp, fontScale: Float = 1f) =
    composeRule.setContent {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
        Box(Modifier.requiredSize(width, height).testTag("window")) { Player(uiState) }
      }
    }

  private fun boundsOf(description: String): Rect =
    composeRule.onNodeWithContentDescription(description).fetchSemanticsNode().boundsInRoot

  /**
   * The seek bar, found by the semantics a `Slider` carries rather than by a test tag: a tag in
   * production code is a hook that only tests use, and this project has none.
   */
  private fun seekBar() =
    composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))

  private fun topOf(text: String): Float =
    composeRule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top

  private fun leftOf(text: String): Float =
    composeRule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.left

  /**
   * The same two readings for a control whose accessible name is a `contentDescription` rather than
   * its own text -- which is every transport button since the design pass. `centreYOf` and not
   * `topOf`, because the play button is deliberately the tallest thing in the row: two controls
   * that share a row no longer share a top edge, and asserting that they did would fail on a
   * layout that is correct.
   */
  private fun centreYOf(description: String): Float =
    composeRule.onNodeWithContentDescription(description).fetchSemanticsNode().boundsInRoot.center.y

  private fun centreYOfText(text: String): Float =
    composeRule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.center.y

  private fun leftOfControl(description: String): Float =
    composeRule.onNodeWithContentDescription(description).fetchSemanticsNode().boundsInRoot.left

  private fun centreXOf(description: String): Float =
    composeRule.onNodeWithContentDescription(description).fetchSemanticsNode().boundsInRoot.center.x

  /** The compose root, which `PlayerScreen`'s `fillMaxSize` fills exactly. */
  private fun screen() = composeRule.onRoot().fetchSemanticsNode().boundsInRoot

  @Test
  fun nothingPlayingSaysSoAndOffersNoTransportControls() {
    show(PlayerUiState.NothingPlaying)

    composeRule.onNodeWithText(NOTHING_PLAYING_LABEL).assertIsDisplayed()
    // The other half, and the half that matters: a screen that rendered the message *and* a row of
    // dead buttons would pass the assertion above on its own.
    composeRule.onNodeWithContentDescription(PLAY_LABEL).assertDoesNotExist()
    composeRule.onNodeWithContentDescription(PAUSE_LABEL).assertDoesNotExist()
    composeRule.onNodeWithContentDescription(NEXT_LABEL).assertDoesNotExist()
    composeRule.onNodeWithContentDescription(PREVIOUS_LABEL).assertDoesNotExist()
    composeRule.onNodeWithContentDescription(ARTWORK_DESCRIPTION).assertDoesNotExist()
  }

  /**
   * Title, artist and album each in **its own place**, proved by comparing their y coordinates
   * rather than by asserting all three are somewhere on screen. With three pairwise-different
   * fixtures and no positional assertion, every permutation of the three passes.
   */
  @Test
  fun theTitleTheArtistAndTheAlbumEachRenderInTheirOwnPlace() {
    show(content())

    composeRule.onNodeWithText(TRACK_TITLE).assertIsDisplayed()
    composeRule.onNodeWithText(TRACK_ARTIST).assertIsDisplayed()
    composeRule.onNodeWithText(TRACK_ALBUM).assertIsDisplayed()

    assertThat(topOf(TRACK_TITLE)).isLessThan(topOf(TRACK_ARTIST))
    assertThat(topOf(TRACK_ARTIST)).isLessThan(topOf(TRACK_ALBUM))
  }

  /**
   * The elapsed time on the left and the total on the right, each formatted from **its own** field.
   * The fixture's position (61 s) and duration (1 h 1 min 1 s) format to different strings on
   * purpose: a screen that printed the duration twice, or swapped them, fails here.
   */
  @Test
  fun theElapsedTimeIsOnTheLeftAndTheTotalOnTheRight() {
    show(content())

    composeRule.onNodeWithText("1:01").assertIsDisplayed()
    composeRule.onNodeWithText("1:01:01").assertIsDisplayed()
    assertThat(leftOf("1:01")).isLessThan(leftOf("1:01:01"))
  }

  /**
   * The seek bar reads [PlayerUiState.Content.displayPositionMs], not `playback.positionMs`. The
   * two are set apart here (a finger parked at 2:30 while the player is at 1:01), which is the only
   * configuration that can tell them apart — and the whole reason `displayPositionMs` exists.
   */
  @Test
  fun theSeekBarFollowsTheDisplayedPositionAndNotThePlayer() {
    show(content(displayPositionMs = 150_000L, isScrubbing = true))

    val range = seekBar()
      .fetchSemanticsNode()
      .config[SemanticsProperties.ProgressBarRangeInfo]

    assertThat(range).isEqualTo(ProgressBarRangeInfo(150_000f, 0f..3_661_000f))
    // ...and the elapsed label under it agrees with the thumb rather than with the player.
    composeRule.onNodeWithText("2:30").assertIsDisplayed()
  }

  @Test
  fun theTransportButtonsFollowWhetherThereIsAnythingEitherSide() {
    show(content(PLAYING.copy(hasPrevious = false, hasNext = true)))

    composeRule.onNodeWithContentDescription(PREVIOUS_LABEL).assertIsNotEnabled()
    composeRule.onNodeWithContentDescription(NEXT_LABEL).assertIsEnabled()
  }

  /** The other way round, so neither button can be wired to the wrong flag or to a constant. */
  @Test
  fun theTransportButtonsFollowTheOtherEndOfTheQueueToo() {
    show(content(PLAYING.copy(hasPrevious = true, hasNext = false)))

    composeRule.onNodeWithContentDescription(PREVIOUS_LABEL).assertIsEnabled()
    composeRule.onNodeWithContentDescription(NEXT_LABEL).assertIsNotEnabled()
  }

  @Test
  fun theButtonOffersPauseWhilePlaying() {
    show(content(PLAYING.copy(isPlaying = true)))

    composeRule.onNodeWithContentDescription(PAUSE_LABEL).assertIsDisplayed()
    composeRule.onNodeWithContentDescription(PLAY_LABEL).assertDoesNotExist()
  }

  @Test
  fun theButtonOffersPlayWhilePaused() {
    show(content(PLAYING.copy(isPlaying = false)))

    composeRule.onNodeWithContentDescription(PLAY_LABEL).assertIsDisplayed()
    composeRule.onNodeWithContentDescription(PAUSE_LABEL).assertDoesNotExist()
  }

  /**
   * Each control calls **its own** action. A pair of one-line lambdas is exactly where a
   * copy-paste swap survives every coverage gate: both run, both measure covered, and the queue
   * walks backwards.
   */
  @Test
  fun eachTransportControlCallsItsOwnAction() {
    show(content(PLAYING.copy(hasPrevious = true, hasNext = true)))

    composeRule.onNodeWithContentDescription(NEXT_LABEL).performClick()
    assertThat(actions).containsExactly("next")

    composeRule.onNodeWithContentDescription(PREVIOUS_LABEL).performClick()
    assertThat(actions).containsExactly("next", "previous")

    composeRule.onNodeWithContentDescription(PAUSE_LABEL).performClick()
    assertThat(actions).containsExactly("next", "previous", "playPause")

    // The queue button is in the same `Box` as the three above and is the newest thing in it, so
    // it is the one most likely to have been handed a neighbour's lambda.
    composeRule.onNodeWithContentDescription(QUEUE_TITLE).performClick()
    assertThat(actions).containsExactly("next", "previous", "playPause", "openQueue")
  }

  /**
   * There is no other way to the queue in the app, so a player that draws no queue button makes the
   * whole screen unreachable -- and nothing else would notice.
   */
  @Test
  fun theQueueIsReachableFromThePlayer() {
    show(content())

    composeRule.onNodeWithContentDescription(QUEUE_TITLE).assertIsDisplayed()
  }

  /**
   * A real finger drag reports positions **while** it moves and finishes **once**, when it lifts.
   *
   * The order is the assertion: a screen that called `onScrubFinished` on every value change would
   * seek on every drag pixel, and one that never called it would leave the thumb stuck away from
   * the playhead forever. Neither is visible in a screenshot, and neither is reachable from the
   * `SetProgress` semantics action the test below uses — that action invokes both callbacks itself,
   * in one shot, so only a real gesture can tell "many changes, one finish" from "one of each".
   *
   * **`down(center)`, not `down(centerLeft)`, and that cost three device runs to learn.** A press at
   * the exact left edge of the slider's own semantics bounds reaches none of its gesture handlers:
   * the drag reported zero positions and zero finishes, indistinguishable from a screen that had
   * never wired the callbacks at all. From the centre it works, and `advanceEventTime` between the
   * injected events is what makes the two moves arrive as two moves.
   *
   * Two moves rather than one, because pressing the track jumps the thumb to the finger before the
   * delta is applied: a single `moveTo(centerRight)` lands on the far end of the range in one step,
   * and `first < last` then compares a value with itself — which is exactly the vacuous assertion
   * this project keeps finding.
   */
  @Test
  fun draggingTheSeekBarReportsPositionsAndThenFinishesOnce() {
    show(content(displayPositionMs = 0L))

    seekBar().performTouchInput {
      down(center)
      advanceEventTime(16)
      moveTo(Offset(center.x + width * 0.2f, center.y))
      advanceEventTime(16)
      moveTo(centerRight)
      advanceEventTime(16)
      up()
    }
    composeRule.waitForIdle()

    assertThat(scrubbedTo).hasSizeGreaterThanOrEqualTo(2)
    assertThat(scrubbedTo.first()).isLessThan(scrubbedTo.last())
    // Once, at the end. Not once per drag event.
    assertThat(actions).containsExactly("scrubFinished")
  }

  /**
   * The exact value, twice, through the control's own `SetProgress` semantics.
   *
   * The drag above proves the gesture path is wired at all; this proves the **value** survives it.
   * A screen that reported `playback.positionMs`, or a constant, on every change passes the drag
   * test and fails here on the second observation -- the one-observation defect this project
   * records having shipped repeatedly.
   */
  @Test
  fun theSeekBarReportsTheExactPositionItWasSetTo() {
    show(content(displayPositionMs = 0L))

    seekBar().performSemanticsAction(SemanticsActions.SetProgress) { it(1_200_000f) }
    composeRule.waitForIdle()
    assertThat(scrubbedTo).containsExactly(1_200_000L)

    seekBar().performSemanticsAction(SemanticsActions.SetProgress) { it(2_400_000f) }
    composeRule.waitForIdle()
    assertThat(scrubbedTo).containsExactly(1_200_000L, 2_400_000L)
    // Material3's `setProgress` invokes `onValueChange` and then `onValueChangeFinished` (read out
    // of `SliderKt.sliderSemantics`'s bytecode, not assumed), so this also pins that the finish
    // callback is wired to `onScrubFinished` and not to something else.
    assertThat(actions).containsExactly("scrubFinished", "scrubFinished")
  }

  @Test
  fun aBufferingTrackSaysSo() {
    show(content(PLAYING.copy(isBuffering = true)))

    composeRule.onNodeWithText(BUFFERING_LABEL).assertIsDisplayed()
  }

  @Test
  fun aTrackThatIsNotBufferingDoesNotSaySo() {
    show(content(PLAYING.copy(isBuffering = false)))

    composeRule.onNodeWithText(BUFFERING_LABEL).assertDoesNotExist()
  }

  /**
   * The **Hilt-bound** entry point — `PlayerScreen()` with no state argument, which is what `:app`
   * calls — over a real [PlayerViewModel] built on a hand-written [PlaybackControls].
   *
   * This is the one hop nothing else covers. `PlayerViewModelTest` stops at the view model and
   * every case above starts after it, so between them sits an untested wire: `uiState` out of the
   * view model, into the stateless overload, and each control back into a view-model method. A
   * screen that collected the wrong flow, or passed `viewModel::next` to the Previous button, would
   * be green in both of the other suites. "The layer at which a decision was verified versus
   * applied" is this project's own name for that defect.
   *
   * `hiltViewModel()` remains the default argument, so production wiring is unchanged; only that
   * default expression goes unexercised here.
   */
  @Test
  fun theHiltBoundScreenFollowsItsViewModelAndItsControlsReachItAgain() {
    val controls = RecordingPlaybackControls()
    val sleepTimer = RecordingSleepTimer()
    val viewModel = PlayerViewModel(controls, InMemoryRatings(), sleepTimer)
    composeRule.setContent {
      PlayerScreen(
        onBack = { actions += "back" },
        onOpenQueue = { actions += "openQueue" },
        onOpenAlbum = { actions += "openAlbum($it)" },
        onOpenArtist = { libraryId, artistId -> actions += "openArtist($libraryId, $artistId)" },
        viewModel = viewModel,
      )
    }

    composeRule.onNodeWithText(NOTHING_PLAYING_LABEL).assertIsDisplayed()

    controls.publish(PLAYING)
    composeRule.waitUntil(WAIT_MILLIS) {
      composeRule.onAllNodesWithText(TRACK_TITLE).fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithText(TRACK_ARTIST).assertIsDisplayed()

    // ...and back the other way, to the method that belongs to the control that was tapped.
    controls.playerIsPlaying = true
    composeRule.onNodeWithContentDescription(PAUSE_LABEL).performClick()
    composeRule.waitUntil(WAIT_MILLIS) { controls.calls.contains("pause") }
    assertThat(controls.calls).doesNotContain("play", "next", "previous")

    composeRule.onNodeWithContentDescription(NEXT_LABEL).performClick()
    composeRule.waitUntil(WAIT_MILLIS) { controls.calls.contains("next") }
    assertThat(controls.calls).doesNotContain("previous")

    composeRule.onNodeWithContentDescription(SLEEP_TIMER_LABEL).performClick()
    composeRule.onNodeWithText("15 minutes").performClick()
    assertThat(sleepTimer.calls).containsExactly(SleepTimerRequest.Duration(900_000L))
    composeRule.onNodeWithContentDescription(SLEEP_TIMER_LABEL)
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "15 min left"))

    composeRule.onNodeWithContentDescription(CLOSE_PLAYER_LABEL).performClick()
    assertThat(actions).containsExactly("back")
  }

  /**
   * **The cover-art URL never reaches the screen.** It carries the same auth token and per-request
   * salt a stream URL does, and an artwork surface is the easiest place in an app to leak one — into
   * a screenshot, an accessibility read-out, or a `printToString` in somebody's debugging session.
   *
   * Asserted against the whole semantics tree, not against the one node it would most likely land
   * on: a leak into any node's text or content description is the same leak.
   */
  @Test
  fun theArtworkIsLabelledAndItsAuthenticatedUrlNeverReachesTheScreen() {
    show(content())

    composeRule.onNodeWithContentDescription(ARTWORK_DESCRIPTION).assertIsDisplayed()

    val tree = composeRule.onRoot(useUnmergedTree = true).printToString(maxDepth = Int.MAX_VALUE)
    assertThat(tree).doesNotContain(ARTWORK_TOKEN)
    assertThat(tree).doesNotContain(ARTWORK_SALT)
    assertThat(tree).doesNotContain("getCoverArt")
    // A guard on the guard: if the dump were empty or truncated the three assertions above would
    // pass over nothing at all, which is this project's recorded "assertion that cannot fail".
    assertThat(tree).contains(ARTWORK_DESCRIPTION)
  }

  // ---- Plan 6 Task 10: where the sound is coming from ------------------------------------------

  /**
   * A player that keeps showing a play button and says nothing about the speaker is one whose user
   * reaches for the phone's own volume keys and hears nothing change.
   *
   * Two names, not one: a line that read "Playing on Kitchen" from a constant would pass a
   * single-fixture assertion.
   */
  @Test
  fun theScreenNamesTheSpeakerItIsPlayingOn() {
    showWithCast(content(), castDeviceName = "Küche")

    composeRule.onNodeWithText(PLAYING_ON_PREFIX + "Küche").assertIsDisplayed()
    composeRule.onNodeWithText(PLAYING_ON_PREFIX + "Study Amp").assertDoesNotExist()
  }

  @Test
  fun aSecondSpeakerGetsASecondLine() {
    showWithCast(content(), castDeviceName = "Study Amp")

    composeRule.onNodeWithText(PLAYING_ON_PREFIX + "Study Amp").assertIsDisplayed()
  }

  @Test
  fun nothingSaysWhereItIsPlayingWhileTheSoundIsOnThePhone() {
    // The other direction. A line that was always rendered would tell a user their phone is a
    // speaker somewhere else.
    showWithCast(content(), castDeviceName = null)

    composeRule.onNodeWithText(PLAYING_ON_PREFIX, substring = true).assertDoesNotExist()
  }

  @Test
  fun theCastSlotSitsInTheTransportRowAndIsTappable() {
    // Explicitly NOT playing, because the transport button this row is measured against renders
    // `PAUSE_LABEL` while `isPlaying` is true and `PLAY_LABEL` only when it is false -- and the
    // shared `PLAYING` fixture is playing. Written with the default, this asserted the position of
    // a node that was never on screen.
    showWithCast(content(PLAYING.copy(isPlaying = false)), castDeviceName = null)

    // Positional, not "it rendered": a slot dropped at the top of the screen is a control a user's
    // thumb never finds. Same row as Play, to the right of Next.
    //
    // Centre lines rather than top edges, because the design pass made the play button the tallest
    // control in the row on purpose: the cast slot is a text button of ordinary height beside a
    // 68dp circle, so their tops are legitimately ~14dp apart while their centres coincide (the
    // row is `verticalAlignment = CenterVertically`). Comparing tops here would fail on a layout
    // that is correct.
    //
    // Within [SAME_ROW_TOLERANCE_PX], and the number is measured rather than defensive: on
    // `muplay37` this read **2247.5 vs 2248.5**, one pixel apart, because two controls of
    // different odd heights centred on one line round to centres a pixel apart. The defect this
    // assertion exists for -- a slot laid out somewhere other than the transport row -- is
    // hundreds of pixels, so two is a tolerance that cannot hide it.
    assertThat(centreYOfText(CAST_SLOT_LABEL))
      .isCloseTo(centreYOf(PLAY_LABEL), within(SAME_ROW_TOLERANCE_PX))
    assertThat(leftOf(CAST_SLOT_LABEL)).isGreaterThan(leftOfControl(NEXT_LABEL))

    composeRule.onNodeWithText(CAST_SLOT_LABEL).performClick()
    assertThat(actions).contains("cast")
  }

  @Test
  fun aScreenWithNoCastingInTheBuildRendersTheTransportRowUnchanged() {
    // `:feature:player` must build and behave with no casting in the tree at all -- this plan's
    // definition of done requires that dropping casting stays two `git rm`s. Not playing, for the
    // same reason as the test above: `PLAY_LABEL` is what a paused transport row renders.
    show(content(PLAYING.copy(isPlaying = false)))

    composeRule.onNodeWithContentDescription(PLAY_LABEL).assertIsDisplayed()
    composeRule.onNodeWithText(CAST_SLOT_LABEL).assertDoesNotExist()
    composeRule.onNodeWithText(PLAYING_ON_PREFIX, substring = true).assertDoesNotExist()
  }


  // ---- the design review's fixes ---------------------------------------------------------------

  /**
   * **The play button is on the screen's vertical axis, with or without a cast slot in the row.**
   *
   * This is the defect that was visible in `play/screenshots/phone/06-now-playing.png`: the slot
   * was appended *inside* an `Arrangement.Center` row, so the row's own midpoint moved left by half
   * the slot's width and the one control a thumb finds without looking no longer lined up with the
   * artwork above it or with the slider's travel.
   *
   * Measured against the compose root rather than against a neighbour, because "centred" is a claim
   * about the screen. `:app` supplies an `IconButton` here and this suite a `TextButton`; both are
   * wider than [SAME_ROW_TOLERANCE_PX], so a regression cannot slip through on slot width.
   */
  @Test
  fun thePlayButtonSitsOnTheScreensCentreLineWithACastSlotInTheRow() {
    showWithCast(content(PLAYING.copy(isPlaying = false)), castDeviceName = null)

    val axis = screen().center.x
    assertThat(centreXOf(PLAY_LABEL)).isCloseTo(axis, within(SAME_ROW_TOLERANCE_PX))
    // The other half of "on the axis": the artwork it is supposed to line up with.
    assertThat(centreXOf(ARTWORK_DESCRIPTION)).isCloseTo(axis, within(SAME_ROW_TOLERANCE_PX))
    // ...and the slot is still in the row, and still to the right of Next. Both are asserted by
    // `theCastSlotSitsInTheTransportRowAndIsTappable`; repeated here only as the guard that this
    // test is not passing because the slot stopped being rendered.
    composeRule.onNodeWithText(CAST_SLOT_LABEL).assertIsDisplayed()
  }

  /**
   * The cover, the name and the controls are one group: what room there is, is around it and not in
   * it. The hole between the cover and the name was 250dp on a tall phone.
   */
  @Test
  fun onATallScreenTheRoomIsAroundThePlayerAndNotInIt() {
    showIn(content(), width = 360.dp, height = 860.dp)

    val density = composeRule.density
    val window = composeRule.onNodeWithTag("window").fetchSemanticsNode().boundsInRoot
    val artwork = boundsOf(ARTWORK_DESCRIPTION)
    // As wide as it can be.
    assertThat(artwork.width).isCloseTo(with(density) { 320.dp.toPx() }, within(SAME_ROW_TOLERANCE_PX))
    assertThat(topOf(TRACK_TITLE) - artwork.bottom)
      .isCloseTo(with(density) { NitrosonicSpacing.xl.toPx() }, within(SAME_ROW_TOLERANCE_PX))

    val above = artwork.top - boundsOf(CLOSE_PLAYER_LABEL).bottom
    val below = window.bottom - boundsOf(THUMB_UP_LABEL).bottom
    assertThat(above).isGreaterThan(with(density) { NitrosonicSpacing.xl.toPx() })
    assertThat(above).isCloseTo(below, within(with(density) { NitrosonicSpacing.lg.toPx() }))
  }

  /** The cover gives way, and nothing has to be scrolled to. */
  @Test
  fun onAShortScreenTheArtworkShrinksAndEveryControlIsThere() {
    showIn(content(PLAYING.copy(repeat = Repeat.OFF)), width = 360.dp, height = 560.dp)

    val window = composeRule.onNodeWithTag("window").fetchSemanticsNode().boundsInRoot
    val artwork = boundsOf(ARTWORK_DESCRIPTION)
    assertThat(artwork.width).isEqualTo(artwork.height)
    assertThat(artwork.width).isLessThan(with(composeRule.density) { 320.dp.toPx() })
    for (label in listOf(PAUSE_LABEL, QUEUE_TITLE, repeatLabel(Repeat.OFF), THUMB_UP_LABEL, SLEEP_TIMER_LABEL)) {
      composeRule.onNodeWithContentDescription(label).assertIsDisplayed()
      assertThat(boundsOf(label).bottom).describedAs(label).isLessThanOrEqualTo(window.bottom)
    }
  }

  /** On a small screen with the text at its largest there is too much of it, and it scrolls. */
  @Test
  fun withLargeTextOnASmallScreenEverythingCanBeReached() {
    val state = content(
      PLAYING.copy(
        title = "A title that needs both of the lines it is given on a phone",
        repeat = Repeat.OFF,
        libraryId = 1,
        artistId = "ar-1",
        albumId = "al-1",
      ),
      sleepTimer = SleepTimerState.Running(2_700_000L, untilEndOfChapter = false, isFading = false),
      ratingFailed = true,
    )
    showIn(state, width = 340.dp, height = 480.dp, fontScale = 1.6f)

    assertThat(boundsOf(ARTWORK_DESCRIPTION).width).isGreaterThan(0f)
    composeRule.onNodeWithText(TRACK_ARTIST).performScrollTo().performClick()
    composeRule.onNodeWithText(TRACK_ALBUM).performScrollTo().performClick()
    composeRule.onNodeWithContentDescription(PAUSE_LABEL).performScrollTo().performClick()
    composeRule.onNodeWithContentDescription(repeatLabel(Repeat.OFF)).performScrollTo().performClick()
    composeRule.onNodeWithText(RATING_FAILED_LABEL).performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithContentDescription(SLEEP_TIMER_LABEL).performScrollTo().performClick()
    composeRule.onNodeWithText("Turn off").performClick()

    assertThat(actions).containsExactly(
      "openArtist(1, ar-1)", "openAlbum(al-1)", "playPause", "repeat", "sleepTimer(Turn off)",
    )
  }

  // ---- The way out, and the names that lead somewhere ----

  @Test
  fun thePlayerCanBeClosedWhateverIsPlaying() {
    var uiState: PlayerUiState by mutableStateOf(content())
    composeRule.setContent { Player(uiState) }

    composeRule.onNodeWithContentDescription(CLOSE_PLAYER_LABEL).performClick()
    uiState = PlayerUiState.NothingPlaying
    composeRule.onNodeWithContentDescription(CLOSE_PLAYER_LABEL).performClick()

    assertThat(actions).containsExactly("back", "back")
  }

  @Test
  fun theArtistAndTheAlbumEachOpenTheirOwn() {
    show(content(PLAYING.copy(libraryId = 2, artistId = "ar-1", albumId = "al-1")))

    composeRule.onNodeWithText(TRACK_ARTIST).performClick()
    composeRule.onNodeWithText(TRACK_ALBUM).performClick()

    assertThat(actions).containsExactly("openArtist(2, ar-1)", "openAlbum(al-1)")
  }

  /** Two lines of text a few pixels apart, and each is as big as a finger without the other's help. */
  @Test
  fun theArtistAndTheAlbumAreTwoTargetsAndNotOneOverTheOther() {
    show(content(PLAYING.copy(libraryId = 2, artistId = "ar-1", albumId = "al-1")))

    for (line in listOf(TRACK_ARTIST, TRACK_ALBUM)) {
      composeRule.onNodeWithText(line)
        .assertHeightIsAtLeast(NitrosonicSpacing.minTouchTarget)
        .assertWidthIsAtLeast(NitrosonicSpacing.minTouchTarget)
    }
    val artist = composeRule.onNodeWithText(TRACK_ARTIST).fetchSemanticsNode().touchBoundsInRoot
    val album = composeRule.onNodeWithText(TRACK_ALBUM).fetchSemanticsNode().touchBoundsInRoot
    assertThat(artist.overlaps(album)).isFalse
  }

  /** A queue saved by an earlier version knows no ids: a name then, and not a button that is dead. */
  @Test
  fun aNameThatLeadsNowhereIsNotAButton() {
    show(content(PLAYING.copy(libraryId = null, artistId = "ar-1", albumId = null)))

    for (line in listOf(TRACK_ARTIST, TRACK_ALBUM)) {
      composeRule.onNodeWithText(line).assertIsDisplayed().assertHasNoClickAction()
    }
  }

  // ---- The sleep timer ----

  @Test
  fun theMoonOffersTheTimesAndTheEndOfTheSong() {
    show(content())

    composeRule.onNodeWithContentDescription(SLEEP_TIMER_LABEL)
      .assertHeightIsAtLeast(NitrosonicSpacing.minTouchTarget)
      .assertWidthIsAtLeast(NitrosonicSpacing.minTouchTarget)
      .performClick()
    composeRule.onNodeWithText("5 more minutes").assertDoesNotExist()
    composeRule.onNodeWithText("End of this song").performClick()

    assertThat(actions).containsExactly("sleepTimer(End of this song)")
    // The menu has gone again.
    composeRule.onNodeWithText("30 minutes").assertDoesNotExist()
  }

  @Test
  fun aRunningTimerShowsWhatIsLeftAndCanBeExtendedAndTurnedOff() {
    show(
      content(sleepTimer = SleepTimerState.Running(2_700_000L, untilEndOfChapter = false, isFading = false)),
    )

    composeRule.onNodeWithText("45 min", useUnmergedTree = true).assertIsDisplayed()
    val moon = composeRule.onNodeWithContentDescription(SLEEP_TIMER_LABEL)
    moon.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "45 min left"))
    moon.performClick()
    composeRule.onNodeWithText("5 more minutes").performClick()
    moon.performClick()
    composeRule.onNodeWithText("Turn off").performClick()

    assertThat(actions).containsExactly("sleepTimer(5 more minutes)", "sleepTimer(Turn off)")
  }

  /** The three of the second row hang under the three of the first. */
  @Test
  fun theRepeatButtonIsOnTheLeftAndTheMoonOnTheRight() {
    show(content(PLAYING.copy(repeat = Repeat.OFF)))

    val axis = screen().center.x
    val repeat = boundsOf(repeatLabel(Repeat.OFF))
    val moon = boundsOf(SLEEP_TIMER_LABEL)
    assertThat(repeat.right).isLessThan(boundsOf(THUMB_DOWN_LABEL).left)
    assertThat(moon.left).isGreaterThan(boundsOf(THUMB_UP_LABEL).right)
    assertThat(axis - repeat.center.x).isCloseTo(moon.center.x - axis, within(SAME_ROW_TOLERANCE_PX))
  }

  /**
   * The track name is a heading, so TalkBack's headings gesture lands on "what is this screen
   * about" instead of walking the transport row first.
   *
   * The artist and album deliberately are **not**: three headings stacked in a column is the same
   * as none, and the assertion below is what stops a later pass from marking all three.
   */
  @Test
  fun theTrackTitleIsAHeadingAndTheTwoLinesUnderItAreNot() {
    show(content())

    composeRule.onNodeWithText(TRACK_TITLE)
      .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    for (line in listOf(TRACK_ARTIST, TRACK_ALBUM)) {
      val heading = composeRule.onNodeWithText(line)
        .fetchSemanticsNode().config.getOrNull(SemanticsProperties.Heading)
      assertThat(heading).describedAs("\"%s\" is marked as a heading", line).isNull()
    }
  }

  /**
   * Every transport control is at least [NitrosonicSpacing.minTouchTarget] in both directions.
   *
   * `IconButton`'s own container is 40dp and it relies on `minimumInteractiveComponentSize` to pad
   * the *touch* area out to 48; that is hittable but it measures as 40, so this asserts the size
   * the screen actually asks for rather than the padding a default happens to add.
   */
  @Test
  fun everyTransportControlIsAtLeastAThumbAcross() {
    show(content(PLAYING.copy(hasPrevious = true, hasNext = true, isPlaying = false)))

    for (label in listOf(PREVIOUS_LABEL, PLAY_LABEL, NEXT_LABEL)) {
      composeRule.onNodeWithContentDescription(label)
        .assertWidthIsAtLeast(NitrosonicSpacing.minTouchTarget)
        .assertHeightIsAtLeast(NitrosonicSpacing.minTouchTarget)
    }
  }

  /**
   * **A failed track says so, on the screen, above the transport row.**
   *
   * Before this the only signal was `isPlaying = false`, which is what a *pause* looks like. The
   * assertion is on the sentence a user reads, not on a state field, because the defect was that
   * the state existed and reached nobody.
   */
  @Test
  fun aFailedTrackShowsWhyPlaybackStoppedAndOffersAWayBack() {
    show(content(PLAYING.copy(isPlaying = false, failure = PlaybackFailure.Connection)))

    composeRule.onNodeWithText(PlaybackFailure.Connection.message()).assertIsDisplayed()
    composeRule.onNodeWithText(RETRY_LABEL).assertIsDisplayed()
  }

  /** The message is not decoration: its button reaches the caller's retry and nothing else. */
  @Test
  fun theRetryButtonReportsARetryRatherThanAPlay() {
    show(content(PLAYING.copy(isPlaying = false, failure = PlaybackFailure.Server)))

    composeRule.onNodeWithText(RETRY_LABEL).performClick()

    assertThat(actions).containsExactly("retry")
  }

  /**
   * The other side of it. A healthy screen must not grow an error, and it must not grow a second
   * "Try again" button competing with the transport row -- which is what a `Message` rendered
   * unconditionally would do.
   */
  @Test
  fun aHealthyTrackShowsNoErrorAndNoRetryButton() {
    show(content(PLAYING))

    composeRule.onAllNodesWithText(RETRY_LABEL).assertCountEquals(0)
    for (failure in PlaybackFailure.entries) {
      composeRule.onAllNodesWithText(failure.message()).assertCountEquals(0)
    }
  }

  /**
   * The transport row stays reachable, because that is the thing the error's height could take.
   * `Message` brings 32dp of padding above and below plus a button, and the artwork makes room for
   * it -- but that is a claim about layout, so it is measured rather than asserted in a comment.
   */
  @Test
  fun theTransportRowIsStillOnScreenUnderAnErrorMessage() {
    show(content(PLAYING.copy(isPlaying = false, failure = PlaybackFailure.Unplayable)))

    for (label in listOf(PREVIOUS_LABEL, PLAY_LABEL, NEXT_LABEL)) {
      composeRule.onNodeWithContentDescription(label)
        .assertIsDisplayed()
        .assertHeightIsAtLeast(NitrosonicSpacing.minTouchTarget)
    }
  }

  private companion object {
    /**
     * How far apart two controls' centre lines may be and still be "in the same row".
     *
     * Two pixels, measured: see `theCastSlotSitsInTheTransportRowAndIsTappable`. A control in a
     * different row is off by hundreds.
     */
    const val SAME_ROW_TOLERANCE_PX = 2f

    /**
     * Stands in for `:feature:castpicker`'s `CastButton`, which this module deliberately cannot see.
     * The slot is a `@Composable () -> Unit`; what goes in it is `:app`'s business.
     */
    const val CAST_SLOT_LABEL = "Cast slot"
  }

  // ---- The thumbs ----

  @Test
  fun bothThumbsAreOnTheScreenWhileSomethingIsPlaying() {
    show(content())

    composeRule.onNodeWithContentDescription(THUMB_UP_LABEL).assertExists()
    composeRule.onNodeWithContentDescription(THUMB_DOWN_LABEL).assertExists()
  }

  @Test
  fun tappingAThumbReportsWhichOneRatherThanJustThatSomethingWasTapped() {
    // Two controls whose only difference is which value they send: a screen that wired both to the
    // same callback would pass any test that only counted taps.
    show(content())

    composeRule.onNodeWithContentDescription(THUMB_DOWN_LABEL).performClick()
    composeRule.onNodeWithContentDescription(THUMB_UP_LABEL).performClick()

    assertThat(thumbs).containsExactly(SongRating.Demoted, SongRating.Promoted)
  }

  @Test
  fun aLitThumbSaysSoInItsAccessibleNameRatherThanOnlyInItsColour() {
    // The lit state is a colour, which a screen reader cannot report and a colour-blind user may
    // not see. The name carries it too.
    show(content(rating = SongRating.Promoted))

    composeRule.onNodeWithContentDescription("$THUMB_UP_LABEL, $THUMB_ON_SUFFIX").assertExists()
    // ...and only the one that is lit: the other keeps its plain name.
    composeRule.onNodeWithContentDescription(THUMB_DOWN_LABEL).assertExists()
  }

  @Test
  fun aRatingThatFailedToSaveSaysSoOnTheScreen() {
    // Without this the only evidence is a thumb that did not light, which reads as a missed tap.
    show(content(ratingFailed = true))

    composeRule.onNodeWithText(RATING_FAILED_LABEL).assertExists()
  }

  @Test
  fun nothingSaysARatingFailedWhenNoneHas() {
    show(content())

    composeRule.onNodeWithText(RATING_FAILED_LABEL).assertDoesNotExist()
  }

  // ---- Repeat ----

  @Test
  fun theRepeatButtonSaysWhichModeItIsInAndReportsATap() {
    var repeat by mutableStateOf(Repeat.OFF)
    composeRule.setContent {
      Player(content(PLAYING.copy(repeat = repeat)))
    }

    for (mode in listOf(Repeat.OFF, Repeat.ALL, Repeat.ONE, Repeat.OFF)) {
      composeRule.onNodeWithContentDescription(repeatLabel(mode))
        .assertHeightIsAtLeast(48.dp)
        .performClick()
      repeat = repeat.next()
    }
    assertThat(actions).hasSize(4).containsOnly("repeat")
  }

  @Test
  fun aPlayerThatCannotRepeatOffersNoRepeatButton() {
    show(content(PLAYING.copy(repeat = null)))

    for (mode in Repeat.entries) {
      composeRule.onNodeWithContentDescription(repeatLabel(mode)).assertDoesNotExist()
    }
  }

  // ---- On its side ----

  @Test
  fun aPhoneOnItsSideShowsTheArtworkAndReachesEveryControl() {
    // A phone's 800x360, less the bars above and below.
    showIn(content(PLAYING.copy(repeat = Repeat.OFF)), width = 740.dp, height = 300.dp)

    val window = composeRule.onNodeWithTag("window").fetchSemanticsNode().boundsInRoot
    val artwork = composeRule.onNodeWithContentDescription(ARTWORK_DESCRIPTION).fetchSemanticsNode()
    assertThat(artwork.size.width).isEqualTo(artwork.size.height)
    assertThat(artwork.size.height).isGreaterThan(window.height.toInt() / 2)
    // Beside it, so it takes none of the controls' height.
    val title = composeRule.onNodeWithText(TRACK_TITLE).fetchSemanticsNode()
    assertThat(title.positionInRoot.x).isGreaterThan(artwork.boundsInRoot.right)

    composeRule.onNodeWithContentDescription(PAUSE_LABEL).performScrollTo().performClick()
    composeRule.onNodeWithContentDescription(repeatLabel(Repeat.OFF)).performScrollTo().performClick()
    assertThat(actions).containsExactly("playPause", "repeat")
  }
}
