package io.github.helios57.muplay.book

import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.muplay.media.BookChapter
import io.github.helios57.muplay.media.PlaybackFailure
import io.github.helios57.muplay.media.SleepTimerController
import io.github.helios57.muplay.model.BookSettings
import io.github.helios57.muplay.model.Bookmark
import io.github.helios57.muplay.model.SkipLengths
import io.github.helios57.muplay.model.SleepTimerState
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The audiobook player, composed for real on a device against a [BookPlayerUiState] built by hand.
 *
 * No Hilt graph, no media session, no sleep-timer controller: [BookPlayerContent] is the stateless
 * half. `BookPlayerUiStateTest` already gates what the state *is*; what this suite gates is what
 * the screen does with it -- which control sends which value, and in which direction.
 *
 * camelCase method names: D8 refuses a space in any `SimpleName` at DEX 035.
 */
@RunWith(AndroidJUnit4::class)
class BookPlayerContentTest {

  @get:Rule
  val composeRule = createComposeRule()

  private val actions = mutableListOf<String>()
  private val nudges = mutableListOf<Long>()
  private val speeds = mutableListOf<Float>()
  private val seeked = mutableListOf<BookChapter>()
  private val presets = mutableListOf<Long>()
  private val seekedInChapter = mutableListOf<Pair<BookChapter?, Long>>()
  private val seekedInBook = mutableListOf<Long>()
  private val skipLengths = mutableListOf<SkipLengths>()
  private val notes = mutableListOf<String>()
  private val openedBookmarks = mutableListOf<Bookmark>()
  private val deletedBookmarks = mutableListOf<Bookmark>()

  private fun show(
    state: BookPlayerUiState,
    heightDp: Int? = null,
    castDeviceName: String? = null,
  ) {
    composeRule.setContent { Player(state, heightDp, castDeviceName) }
  }

  @Composable
  private fun Player(state: BookPlayerUiState, heightDp: Int? = null, castDeviceName: String? = null) {
    BookPlayerContent(
      state = state,
      onPlayPause = { actions += "playPause" },
      onPreviousChapter = { actions += "previous" },
      onNextChapter = { actions += "next" },
      onNudge = { nudges += it },
      onSpeed = { speeds += it },
      onChapter = { seeked += it },
      onSleepPreset = { presets += it },
      onEndOfChapter = { actions += "endOfChapter" },
      onCancelTimer = { actions += "cancelTimer" },
      onExtendTimer = { actions += "extendTimer" },
      onSeekInChapter = { chapter, positionMs -> seekedInChapter += chapter to positionMs },
      onSeekBook = { seekedInBook += it },
      onSkipSilence = { actions += "skipSilence=$it" },
      onSkipLengths = { skipLengths += it },
      onAddBookmark = { actions += "addBookmark" },
      onSaveBookmark = { notes += it },
      onDiscardBookmark = { actions += "discardBookmark" },
      onBookmark = { openedBookmarks += it },
      onDeleteBookmark = { deletedBookmarks += it },
      onUndoDeleteBookmark = { actions += "undoDeleteBookmark" },
      coverArtUrl = NO_COVER,
      castDeviceName = castDeviceName,
      castButton = { TextButton(onClick = { actions += "cast" }) { Text(CAST) } },
      modifier = if (heightDp == null) Modifier else Modifier.height(heightDp.dp),
    )
  }

  /**
   * Playing the second of three chapters, ninety seconds in.
   *
   * Ninety seconds of a two-minute chapter is a progress of exactly **0.75**, and the fixture's
   * book position is one hour of four, which is **0.25**. The two are deliberately different: at
   * thirty seconds they would both have been 0.25, and a bar wired to the wrong pair of numbers
   * would have passed.
   */
  private fun content(
    chapterDurationMs: Long = FIRST_CHAPTER_MS,
    chapterCount: Int = 3,
    isPlaying: Boolean = true,
    speed: Float = 1.5f,
    sleepTimer: SleepTimerState = SleepTimerState.Off,
    coverArtId: String? = "cover-1",
    chapters: List<BookChapter> = chapters(),
    bookmarks: List<Bookmark> = emptyList(),
    offersBookmarkUndo: Boolean = false,
    bookmarkDraftPlace: String? = null,
    chapterNumber: Int = 2,
    failure: PlaybackFailure? = null,
  ) = BookPlayerUiState.Content(
    bookTitle = STARTED_TITLE,
    author = STARTED_AUTHOR,
    coverArtId = coverArtId,
    currentChapter = chapters.getOrNull(chapterNumber - 1),
    chapterTitle = SECOND_CHAPTER_TITLE,
    chapterNumber = chapterNumber,
    chapterCount = chapterCount,
    positionInChapterMs = POSITION_IN_CHAPTER_MS,
    chapterDurationMs = chapterDurationMs,
    chapterRemainingMs = CHAPTER_REMAINING_MS,
    bookPositionMs = STARTED_POSITION_MS,
    bookDurationMs = BOOK_DURATION_MS,
    bookRemainingMs = BOOK_DURATION_MS - STARTED_POSITION_MS,
    isPlaying = isPlaying,
    speed = speed,
    skipSilence = false,
    sleepTimer = sleepTimer,
    chapters = chapters,
    skipLengths = SkipLengths(backSeconds = SKIP_BACK_S, forwardSeconds = SKIP_FORWARD_S),
    bookmarks = bookmarkRows(bookmarks, chapters),
    offersBookmarkUndo = offersBookmarkUndo,
    bookmarkDraftPlace = bookmarkDraftPlace,
    failure = failure,
  )

  /**
   * Brings [text] into the composition before asserting on it.
   *
   * The player is a `LazyColumn` under a 200dp cover, so most of its controls start below the fold
   * on a phone and are not composed at all. That matters twice: an assertion about an uncomposed
   * node fails with "no node found", and an `assertDoesNotExist` about one *passes* for a reason
   * that has nothing to do with the code. Every absence assertion in this file is therefore made
   * either on a state that renders one node in total, or after scrolling to the very item that
   * would have contained the missing node -- and the sleep-timer presets live inside the same
   * `item { }` as the button that opens them, so composing one composes the other.
   */
  private fun scrollTo(text: String) = reveal(hasText(text))

  /**
   * The same, for a control whose accessible name is a `contentDescription` rather than its own
   * text -- which is every transport button since the design pass.
   *
   * It has to exist rather than being folded into [scrollTo], and the reason is the trap this
   * file's own header warns about: `performScrollToNode(hasText(...))` for a control that no longer
   * carries text fails at the *scroll*, and every `assertDoesNotExist`/`countOf(..) == 0` after it
   * would then be passing on a node that was never composed. That is the assertion-that-cannot-fail
   * shape, arriving by way of a helper.
   */
  private fun scrollToControl(description: String) = reveal(hasContentDescription(description))

  /**
   * Bring [matcher]'s node into view, whether it is pinned or inside the chapter list.
   *
   * Both helpers used to go straight to `performScrollToNode`, which was right when this screen was
   * a single `LazyColumn`. It is not any more: the transport was pinned out of the list precisely
   * so that scrolling to chapter 12 cannot carry play/pause off the screen, and a pinned node is
   * **not in the scrollable container**, so the scroll throws
   * `No node found that matches ... in scrollable container` -- which is what eight tests in this
   * file did the first time they ran against the new layout. The product was right and the finders
   * were stale.
   *
   * The `assertExists()` is the part that must not be dropped. It preserves exactly the property
   * the old helper's comment existed to protect: a control that was never composed fails HERE and
   * says so, rather than letting every later `assertDoesNotExist` / `countOf(..) == 0` pass
   * vacuously on a node that was never there. It comes after the scroll because a row below the
   * fold of the list is not composed until something scrolls to it, and the scroll is best-effort
   * because pinned content is in no list.
   */
  private fun reveal(matcher: SemanticsMatcher) {
    runCatching { composeRule.onNode(hasScrollAction()).performScrollToNode(matcher) }
    composeRule.onNode(matcher).assertExists()
  }

  /**
   * Where a finger moving left has to stop for the thumb to be in the middle. A slider follows only
   * once the finger has gone further than a tap may wander, and it keeps that distance.
   */
  private fun TouchInjectionScope.leftOntoTheMiddle(): Offset =
    center.copy(x = centerX - viewConfiguration.touchSlop)

  private fun topOf(text: String): Float =
    composeRule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y

  /** Where the chapter's slider stands. */
  private fun progress(): Float = composeRule
    .onNodeWithContentDescription(CHAPTER_SCRUBBER_LABEL)
    .fetchSemanticsNode()
    .config[SemanticsProperties.ProgressBarRangeInfo]
    .current

  private fun countOf(text: String): Int =
    composeRule.onAllNodesWithText(text).fetchSemanticsNodes().size

  /** [countOf], for a control named by its `contentDescription`. */
  private fun countOfControl(description: String): Int =
    composeRule.onAllNodesWithContentDescription(description).fetchSemanticsNodes().size

  // ---- nothing playing -------------------------------------------------------------------------

  /**
   * The one state that renders a single node, which is what makes every absence below sound: there
   * is no lazy list here to hide a control in.
   */
  @Test
  fun nothingPlayingSaysSoAndOffersNoTransportAtAll() {
    show(BookPlayerUiState.NothingPlaying)

    composeRule.onNodeWithText(NOTHING_PLAYING_LABEL).assertIsDisplayed()
    composeRule.onNodeWithContentDescription(PLAY_LABEL).assertDoesNotExist()
    composeRule.onNodeWithContentDescription(PAUSE_LABEL).assertDoesNotExist()
    composeRule.onNodeWithContentDescription(NEXT_CHAPTER_LABEL).assertDoesNotExist()
    composeRule.onNodeWithContentDescription(PREVIOUS_CHAPTER_LABEL).assertDoesNotExist()
    composeRule.onNodeWithContentDescription(skipBackLabel(SKIP_BACK_S)).assertDoesNotExist()
    composeRule.onNodeWithContentDescription(skipForwardLabel(SKIP_FORWARD_S)).assertDoesNotExist()
    composeRule.onNodeWithText(SLEEP_TIMER_LABEL).assertDoesNotExist()
    composeRule.onNodeWithContentDescription(BOOK_COVER_LABEL).assertDoesNotExist()
  }

  // ---- what is on screen -----------------------------------------------------------------------

  /**
   * The book's title and the chapter's title each in their own place. Two strings and no
   * positional assertion would let a screen that printed the chapter twice pass.
   */
  @Test
  fun theBookTitleAndTheChapterTitleEachRenderInTheirOwnPlace() {
    show(content())

    assertThat(topOf(STARTED_TITLE)).isLessThan(topOf(SECOND_CHAPTER_TITLE))
  }

  /**
   * The cover carries an accessible name here and not on the shelf.
   *
   * That asymmetry is deliberate and documented in `BookCover`: a shelf row already renders the
   * title as text beside the image, so a described cover would make an
   * `onNodeWithContentDescription` in a journey ambiguous and read the book out twice. The player
   * has one cover and it is the screen's subject.
   */
  @Test
  fun theCoverIsNamedForAScreenReaderOnThePlayer() {
    show(content(coverArtId = "cover-1"))

    composeRule.onNodeWithContentDescription(BOOK_COVER_LABEL).assertExists()
  }

  /** A book with no `coverArt` id gets a neutral placeholder, which names nothing. */
  @Test
  fun aBookWithNoCoverArtGetsAPlaceholderRatherThanADescribedImage() {
    show(content(coverArtId = null))

    composeRule.onNodeWithContentDescription(BOOK_COVER_LABEL).assertDoesNotExist()
    // The rest of the screen is unaffected -- a missing cover is not a missing player.
    composeRule.onNodeWithText(STARTED_TITLE).assertIsDisplayed()
  }

  @Test
  fun theChapterCounterReadsOneBasedAndNamesHowManyThereAre() {
    show(content())

    composeRule.onNodeWithText("Chapter 2 of 3").assertIsDisplayed()
  }

  /**
   * "Chapter 0 of 0" on a book whose extraction has not returned is worse than saying nothing, so
   * the whole line is absent rather than zeroed. The counter is at the top of the screen, so it
   * is composed whenever it exists and this absence is not a scrolling artefact.
   */
  @Test
  fun theChapterCounterIsAbsentUntilTheChaptersAreKnown() {
    show(content(chapterCount = 0, chapters = emptyList()))

    assertThat(countOf("Chapter 0 of 0")).isZero()
    assertThat(countOf("Chapter 2 of 0")).isZero()
    // ...and the transport is still there, because a book whose chapters have not arrived is still
    // playing and still has to be pausable.
    scrollToControl(PAUSE_LABEL)
    composeRule.onNodeWithContentDescription(PAUSE_LABEL).assertIsDisplayed()
  }

  @Test
  fun theClockReadsThePositionWithinTheChapterOverTheChaptersOwnLength() {
    show(content())

    val expected = "${formatClock(POSITION_IN_CHAPTER_MS)} / ${formatClock(FIRST_CHAPTER_MS)}"
    scrollTo(expected)
    composeRule.onNodeWithText(expected).assertIsDisplayed()
    // The book's remaining time is a different sentence in a different place, not the same number
    // twice.
    composeRule.onNodeWithText(formatRemaining(BOOK_DURATION_MS - STARTED_POSITION_MS))
      .assertIsDisplayed()
  }

  /**
   * 90 s of a 120 s chapter is 0.75; the same player's book position is one hour of four, which is
   * 0.25. So a bar wired to the book rather than to the chapter reads a different number here
   * rather than coincidentally the same one.
   */
  @Test
  fun theProgressBarReadsThePositionWithinTheChapterRatherThanWithinTheBook() {
    show(content(chapterDurationMs = FIRST_CHAPTER_MS))

    scrollTo("${formatClock(POSITION_IN_CHAPTER_MS)} / ${formatClock(FIRST_CHAPTER_MS)}")

    assertThat(progress())
      .isEqualTo(POSITION_IN_CHAPTER_MS.toFloat() / FIRST_CHAPTER_MS)
  }

  /**
   * A chapter whose length is not known yet arrives as `0`, and `x / 0f` is `Infinity` -- which a
   * progress bar renders as **full** for a book that has barely started. The guard in
   * `BookPlayerContent` folds that to zero, and this is the only tier that can see it.
   */
  @Test
  fun aChapterOfUnknownLengthLeavesTheProgressBarEmptyRatherThanFull() {
    show(content(chapterDurationMs = 0L))

    scrollTo("${formatClock(POSITION_IN_CHAPTER_MS)} / ${formatClock(0L)}")

    assertThat(progress()).isEqualTo(0f)
  }

  // ---- the controls ----------------------------------------------------------------------------

  @Test
  fun aPlayingBookOffersPauseRatherThanPlay() {
    show(content(isPlaying = true))

    scrollToControl(PAUSE_LABEL)
    composeRule.onNodeWithContentDescription(PAUSE_LABEL).assertIsDisplayed()
    assertThat(countOfControl(PLAY_LABEL)).isZero()

    composeRule.onNodeWithContentDescription(PAUSE_LABEL).performClick()
    assertThat(actions).containsExactly("playPause")
  }

  @Test
  fun aPausedBookOffersPlayRatherThanPause() {
    show(content(isPlaying = false))

    scrollToControl(PLAY_LABEL)
    composeRule.onNodeWithContentDescription(PLAY_LABEL).assertIsDisplayed()
    assertThat(countOfControl(PAUSE_LABEL)).isZero()
  }

  /**
   * The two skips move in **opposite** directions, each by the length the listener chose for it.
   * The two lengths differ, so a screen that used one of them twice fails as well as one that sent
   * the same sign twice.
   */
  @Test
  fun theSkipButtonsMoveTheirOwnLengthsInOppositeDirections() {
    show(content())

    composeRule.onNodeWithContentDescription(skipBackLabel(SKIP_BACK_S)).performClick()
    composeRule.onNodeWithContentDescription(skipForwardLabel(SKIP_FORWARD_S)).performClick()

    assertThat(nudges).containsExactly(-SKIP_BACK_S * 1_000L, SKIP_FORWARD_S * 1_000L)
  }

  /** What a finger does: one seek, when it lifts, and none on the way. */
  @Test
  fun draggingTheChaptersSliderSeeksOnceWhereTheFingerLifts() {
    show(content())
    val slider = composeRule.onNodeWithContentDescription(CHAPTER_SCRUBBER_LABEL)

    slider.performTouchInput {
      down(Offset(width * 0.75f, centerY))
      moveTo(Offset(width * 0.6f, centerY))
      moveTo(leftOntoTheMiddle())
    }
    assertThat(seekedInChapter).isEmpty()
    val clockUnderTheFinger = composeRule.onNodeWithText("/ 2:00", substring = true)
      .fetchSemanticsNode().config[SemanticsProperties.Text].single().text
    slider.performTouchInput { up() }

    assertThat(seekedInChapter).hasSize(1)
    assertThat(clockUnderTheFinger)
      .isEqualTo("${formatClock(seekedInChapter.single().second)} / 2:00")
    assertThat(seekedInChapter.single().first).isEqualTo(chapters()[1])
    assertThat(seekedInChapter.single().second)
      .isCloseTo(FIRST_CHAPTER_MS / 2, within(FIRST_CHAPTER_MS / 50))
  }

  /** The chapter that was playing when the finger went down is the one that is seeked in. */
  @Test
  fun aChapterEndingUnderTheFingerDoesNotMoveTheSeekIntoTheNextOne() {
    var state by mutableStateOf(content())
    composeRule.setContent { Player(state) }
    val slider = composeRule.onNodeWithContentDescription(CHAPTER_SCRUBBER_LABEL)

    slider.performTouchInput {
      down(Offset(width * 0.75f, centerY))
      moveTo(leftOntoTheMiddle())
    }
    state = content(chapterNumber = 3, chapterDurationMs = THIRD_CHAPTER_MS)
    composeRule.waitForIdle()
    slider.performTouchInput { up() }

    assertThat(seekedInChapter.single().first).isEqualTo(chapters()[1])
    assertThat(seekedInChapter.single().second)
      .isCloseTo(FIRST_CHAPTER_MS / 2, within(FIRST_CHAPTER_MS / 50))
  }

  /** The way TalkBack moves a slider, on both of them, and each reports to its own callback. */
  @Test
  fun bothSlidersCanBeMovedWithoutAFinger() {
    show(content())

    composeRule.onNodeWithContentDescription(CHAPTER_SCRUBBER_LABEL)
      .performSemanticsAction(SemanticsActions.SetProgress) { it(0.25f) }
    composeRule.onNodeWithContentDescription(BOOK_SCRUBBER_LABEL)
      .performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }

    assertThat(seekedInChapter).containsExactly(chapters()[1] to FIRST_CHAPTER_MS / 4)
    assertThat(seekedInBook).containsExactly(BOOK_DURATION_MS / 2)
  }

  @Test
  fun whatIsLeftOfTheChapterIsUnderItsSlider() {
    show(content())

    composeRule.onNodeWithText(chapterRemainingLabel(CHAPTER_REMAINING_MS)).assertIsDisplayed()
  }

  /** Two rows of the same five numbers. Each choice keeps the other row's. */
  @Test
  fun choosingASkipLengthChangesThatSideAndLeavesTheOther() {
    show(content())
    assertThat(countOfControl(skipChoiceDescription(SKIP_BACK_HEADING, 60))).isZero()

    scrollTo(SKIP_LENGTHS_LABEL)
    composeRule.onNodeWithText(SKIP_LENGTHS_LABEL).performClick()
    scrollToControl(skipChoiceDescription(SKIP_FORWARD_HEADING, 60))
    composeRule.onNodeWithContentDescription(skipChoiceDescription(SKIP_BACK_HEADING, SKIP_BACK_S))
      .assertIsSelected()
    composeRule.onNodeWithContentDescription(skipChoiceDescription(SKIP_FORWARD_HEADING, SKIP_BACK_S))
      .assertIsNotSelected()
    composeRule.onNodeWithContentDescription(skipChoiceDescription(SKIP_FORWARD_HEADING, 60))
      .performClick()

    assertThat(skipLengths).containsExactly(SkipLengths(backSeconds = SKIP_BACK_S, forwardSeconds = 60))
  }

  // ---- bookmarks -------------------------------------------------------------------------------

  @Test
  fun addingABookmarkIsOneTapAndTheListIsOfferedOnlyWhenThereIsOne() {
    show(content())

    scrollTo(ADD_BOOKMARK_LABEL)
    composeRule.onNodeWithText(ADD_BOOKMARK_LABEL).performClick()

    assertThat(actions).containsExactly("addBookmark")
    assertThat(countOf(bookmarksButtonLabel(0))).isZero()
  }

  @Test
  fun aBookmarkInTheListJumpsAndItsOwnCrossDeletesIt() {
    show(content(bookmarks = bookmarks()))
    assertThat(countOf(NOTED_BOOKMARK)).isZero()

    scrollTo(bookmarksButtonLabel(2))
    composeRule.onNodeWithText(bookmarksButtonLabel(2)).performClick()
    scrollTo(NOTED_BOOKMARK)
    composeRule.onNodeWithText(NOTED_BOOKMARK).performClick()
    val second = bookmarkRows(bookmarks(), chapters())[1]
    scrollToControl(deleteBookmarkLabel(second))
    composeRule.onNodeWithContentDescription(deleteBookmarkLabel(second)).performClick()

    assertThat(openedBookmarks).containsExactly(bookmarks()[0])
    assertThat(deletedBookmarks).containsExactly(bookmarks()[1])
  }

  /** The last one can be deleted, which takes the list's own button away. The undo stays. */
  @Test
  fun aDeletedBookmarkCanBePutBackAlsoWhenItWasTheOnlyOne() {
    show(content(offersBookmarkUndo = true))

    scrollTo(UNDO_LABEL)
    composeRule.onNodeWithText(BOOKMARK_DELETED_LABEL).assertIsDisplayed()
    composeRule.onNodeWithText(UNDO_LABEL).performClick()

    assertThat(actions).containsExactly("undoDeleteBookmark")
  }

  @Test
  fun theBookmarkDialogNamesThePlaceAndSavesTheNote() {
    show(content(bookmarkDraftPlace = "The Middle, 0:45"))

    composeRule.onNodeWithText("The Middle, 0:45").assertIsDisplayed()
    composeRule.onNode(hasSetTextAction()).performTextInput("A turn")
    composeRule.onNodeWithText(SAVE_BOOKMARK_LABEL).performClick()

    assertThat(notes).containsExactly("A turn")
  }

  @Test
  fun aBookmarkNeedsNoNoteAndCanBeCalledOff() {
    show(content(bookmarkDraftPlace = "The Middle, 0:45"))

    composeRule.onNodeWithText(SAVE_BOOKMARK_LABEL).performClick()
    composeRule.onNodeWithText(CANCEL_LABEL).performClick()

    assertThat(notes).containsExactly("")
    assertThat(actions).containsExactly("discardBookmark")
  }

  /** A phone turned on its side while the note is being typed. */
  @Test
  fun aHalfTypedNoteAndAnOpenListSurviveARotation() {
    val restoration = StateRestorationTester(composeRule)
    var state by mutableStateOf(content(bookmarks = bookmarks()))
    restoration.setContent { Player(state) }
    scrollTo(bookmarksButtonLabel(2))
    composeRule.onNodeWithText(bookmarksButtonLabel(2)).performClick()
    state = content(bookmarks = bookmarks(), bookmarkDraftPlace = "The Middle, 0:45")
    composeRule.onNode(hasSetTextAction()).performTextInput("A turn")

    restoration.emulateSavedInstanceStateRestore()

    composeRule.onNode(hasSetTextAction()).assertTextContains("A turn")
    state = content(bookmarks = bookmarks())
    scrollTo(NOTED_BOOKMARK)
    composeRule.onNodeWithText(NOTED_BOOKMARK).assertExists()
  }

  // ---- the layout ------------------------------------------------------------------------------

  private fun isInTheList(text: String): Boolean =
    composeRule.onAllNodes(hasText(text) and hasAnyAncestor(hasScrollAction()))
      .fetchSemanticsNodes().isNotEmpty()

  /**
   * A phone held sideways. The header is about 530dp and used to be fixed at any height, which left
   * the list no room at all: no speed, no sleep timer, no chapters.
   */
  @Test
  fun onAShortScreenTheHeaderScrollsAndEveryControlIsReachable() {
    show(content(), heightDp = 380)

    assertThat(isInTheList(STARTED_TITLE)).isTrue
    composeRule.onNodeWithContentDescription(PAUSE_LABEL).assertIsDisplayed()
    composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(SLEEP_TIMER_LABEL))
    composeRule.onNodeWithText(SLEEP_TIMER_LABEL).assertIsDisplayed()
    val last = chapterRowLabel(chapters()[2])
    composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(last))
    composeRule.onNodeWithText(last).assertIsDisplayed()
  }

  @Test
  fun onATallScreenTheHeaderStaysPut() {
    show(content(), heightDp = 800)

    assertThat(isInTheList(STARTED_TITLE)).isFalse
    composeRule.onNodeWithText(STARTED_TITLE).assertIsDisplayed()
  }

  private val manyChapters = List(40) { index ->
    BookChapter(
      index = index, title = "Part $index", mediaId = "file-1", itemIndex = 0,
      startInItemMs = index * 1_000L, endInItemMs = (index + 1) * 1_000L, bookStartMs = index * 1_000L,
    )
  }

  @Test
  fun theCurrentChapterIsOneTapAwayInALongList() {
    show(content(chapters = manyChapters, chapterCount = 40, chapterNumber = 30))
    val current = chapterRowLabel(manyChapters[29])
    assertThat(countOf(current)).isZero()

    composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(SHOW_CURRENT_CHAPTER_LABEL))
    composeRule.onNodeWithText(SHOW_CURRENT_CHAPTER_LABEL).performClick()

    composeRule.onNodeWithText(current).assertIsDisplayed()
    composeRule.onNodeWithText(current).assertIsSelected()
  }

  /** Colour alone said which chapter is playing, and TalkBack does not read colour. */
  @Test
  fun onlyTheChapterBeingHeardIsSelected() {
    show(content())

    scrollTo(chapterRowLabel(chapters()[2]))
    composeRule.onNodeWithText(chapterRowLabel(chapters()[1])).assertIsSelected()
    composeRule.onAllNodes(isSelected()).assertCountEquals(1)
  }

  @Test
  fun previousAndNextChapterAreWiredToTwoDifferentActions() {
    show(content())

    scrollToControl(PREVIOUS_CHAPTER_LABEL)
    composeRule.onNodeWithContentDescription(PREVIOUS_CHAPTER_LABEL).performClick()
    composeRule.onNodeWithContentDescription(NEXT_CHAPTER_LABEL).performClick()

    assertThat(actions).containsExactly("previous", "next")
  }

  @Test
  fun aBookCanBeSentToASpeakerFromItsOwnPlayer() {
    show(content())

    composeRule.onNodeWithText(CAST).assertIsDisplayed().performClick()

    assertThat(actions).containsExactly("cast")
    composeRule.onAllNodesWithText(playingOnLabel(SPEAKER)).assertCountEquals(0)
  }

  /** No speaker takes a speed other than 1, so a control for it would do nothing. */
  @Test
  fun aSpeakerTakesThePlaceOfTheControlsThatOnlyWorkOnThisPhone() {
    show(content(speed = 1f), castDeviceName = SPEAKER)

    composeRule.onNodeWithText(playingOnLabel(SPEAKER)).assertIsDisplayed()
    composeRule.onAllNodesWithContentDescription(FASTER_LABEL).assertCountEquals(0)
    composeRule.onAllNodesWithText(SKIP_SILENCE_LABEL).assertCountEquals(0)
    composeRule.onNodeWithText(SLEEP_TIMER_LABEL).assertIsDisplayed()
  }

  @Test
  fun fasterAndSlowerStepFromThePlayersOwnSpeedInOppositeDirections() {
    show(content(speed = 1.5f))

    scrollToControl(FASTER_LABEL)
    composeRule.onNodeWithText(formatSpeed(1.5f)).assertIsDisplayed()
    composeRule.onNodeWithContentDescription(FASTER_LABEL).performClick()
    composeRule.onNodeWithContentDescription(SLOWER_LABEL).performClick()

    assertThat(speeds).containsExactly(1.5f + BookSettings.SPEED_STEP, 1.5f - BookSettings.SPEED_STEP)
  }

  /** Tapping a chapter seeks to *that* chapter. The third of three is tapped, not the first. */
  @Test
  fun tappingAChapterSeeksToThatChapterRatherThanTheFirst() {
    show(content())

    val label = chapterRowLabel(chapters()[2])
    scrollTo(label)
    composeRule.onNodeWithText(label).performClick()

    assertThat(seeked).containsExactly(chapters()[2])
  }

  // ---- the sleep timer -------------------------------------------------------------------------

  /**
   * The presets are behind the button rather than always on screen. They live in the same
   * `item { }` as the button, so scrolling the button into view composes them if they exist --
   * which is what makes this absence a real one.
   */
  @Test
  fun theSleepTimerPresetsAreHiddenUntilTheTimerButtonIsPressed() {
    show(content())

    scrollTo(SLEEP_TIMER_LABEL)
    assertThat(countOf(presetLabel(SleepTimerController.PRESETS.first()))).isZero()
    assertThat(countOf(END_OF_CHAPTER_LABEL)).isZero()

    composeRule.onNodeWithText(SLEEP_TIMER_LABEL).performClick()

    // **`assertIsDisplayed`, and it used to be `assertExists`.** The weaker form was here because
    // `SleepTimerRow` put six presets and `End of chapter` into a plain, non-scrolling `Row` that
    // is wider than any phone, so the last of them were clipped off the right edge and could not
    // be tapped; this file recorded that as an open question rather than answering it. The row is
    // a `FlowRow` now and wraps, so every option is on screen and this asserts it.
    scrollTo(END_OF_CHAPTER_LABEL)
    composeRule.onNodeWithText(presetLabel(SleepTimerController.PRESETS.first())).assertIsDisplayed()
    composeRule.onNodeWithText(END_OF_CHAPTER_LABEL).assertIsDisplayed()
  }

  /**
   * Every preset the **controller** defines is offered, derived from
   * [SleepTimerController.PRESETS] rather than from a list typed out here. A second list is a
   * second answer that drifts, and this project has lost time to exactly that.
   */
  @Test
  fun everyPresetTheControllerDefinesIsOffered() {
    show(content())

    scrollTo(SLEEP_TIMER_LABEL)
    composeRule.onNodeWithText(SLEEP_TIMER_LABEL).performClick()

    scrollTo(END_OF_CHAPTER_LABEL)
    SleepTimerController.PRESETS.forEach { preset ->
      // Displayed, not merely composed: whether a half-asleep listener can actually reach the
      // sixth preset is the whole question this control exists to answer well.
      composeRule.onNodeWithText(presetLabel(preset)).assertIsDisplayed()
    }
  }

  /** Choosing a preset asks for *that* many milliseconds, and closes the row behind it. */
  @Test
  fun choosingAPresetAsksForThatDurationAndClosesTheRow() {
    show(content())

    scrollTo(SLEEP_TIMER_LABEL)
    composeRule.onNodeWithText(SLEEP_TIMER_LABEL).performClick()
    // The second preset, not the first: a row that wired every button to `PRESETS.first()` passes
    // a one-preset version of this test.
    val chosen = SleepTimerController.PRESETS[1]
    composeRule.onNodeWithText(presetLabel(chosen)).performClick()

    assertThat(presets).containsExactly(chosen)
    assertThat(countOf(presetLabel(chosen))).isZero()
  }

  @Test
  fun choosingEndOfChapterIsADifferentRequestFromAnyDuration() {
    show(content())

    scrollTo(SLEEP_TIMER_LABEL)
    composeRule.onNodeWithText(SLEEP_TIMER_LABEL).performClick()
    // **A real `performClick`, which this could not do before.** It used to be
    // `performSemanticsAction(OnClick)`, because `performClick` refuses a node that is not
    // displayed and `End of chapter` was the seventh control in a non-scrolling `Row` wider than
    // the screen -- so the test could prove the wiring and not the reachability, and said so. The
    // `FlowRow` wraps, so the control is on screen and a finger can land on it. This is the
    // assertion that fails against the old layout.
    scrollTo(END_OF_CHAPTER_LABEL)
    composeRule.onNodeWithText(END_OF_CHAPTER_LABEL).performClick()

    assertThat(actions).containsExactly("endOfChapter")
    assertThat(presets).isEmpty()
  }

  /**
   * While a timer runs the button **is** the countdown, so how long is left is readable without
   * opening anything -- the whole affordance for somebody half asleep -- and cancelling is offered
   * beside it.
   */
  @Test
  fun aRunningTimerShowsItsCountdownInPlaceOfTheLabelAndOffersToCancelIt() {
    // 2:05, which collides with nothing else this screen renders.
    val remaining = 125_000L
    show(content(sleepTimer = SleepTimerState.Running(remaining, untilEndOfChapter = false, isFading = false)))

    scrollToControl(CANCEL_TIMER_LABEL)
    composeRule.onNodeWithText(formatClock(remaining)).assertIsDisplayed()
    assertThat(countOf(SLEEP_TIMER_LABEL)).isZero()

    composeRule.onNodeWithContentDescription(CANCEL_TIMER_LABEL).performClick()
    assertThat(actions).containsExactly("cancelTimer")
  }

  /** Beside the countdown and in one tap: it is for somebody who hears the fade begin. */
  @Test
  fun aRunningTimerCanBeExtendedWithoutOpeningAnything() {
    show(content(sleepTimer = SleepTimerState.Running(125_000L, untilEndOfChapter = true, isFading = true)))

    composeRule.onNodeWithContentDescription(EXTEND_TIMER_DESCRIPTION).performClick()

    assertThat(actions).containsExactly("extendTimer")
  }

  @Test
  fun cancellingAndExtendingAreNotOfferedWhileNoTimerIsRunning() {
    show(content(sleepTimer = SleepTimerState.Off))

    scrollTo(SLEEP_TIMER_LABEL)
    assertThat(countOfControl(CANCEL_TIMER_LABEL)).isZero()
    assertThat(countOfControl(EXTEND_TIMER_DESCRIPTION)).isZero()
  }

  /**
   * **A book that stopped says why.**
   *
   * Before this it published `isPlaying = false` and nothing else, which is exactly what a pause
   * looks like -- on the one screen a listener leaves running for hours.
   *
   * The message is the first item in the scrolling list, so it needs no scroll of its own; the
   * assertion is written without one deliberately, because a message a listener has to scroll to
   * find is not a message.
   */
  @Test
  fun aBookThatFailedSaysWhyWithoutScrolling() {
    show(content(isPlaying = false, failure = PlaybackFailure.Connection))

    composeRule.onNodeWithText(PlaybackFailure.Connection.message()).assertIsDisplayed()
  }

  /**
   * The transport button **retries**, so it must say so.
   *
   * `BookPlayerViewModel.playPause` re-prepares a failed player rather than calling `play()` into
   * `STATE_IDLE`, where nothing happens. A listener told "Play" who then hears silence has been
   * misled by the label as well as by the app -- and this assertion is what makes the label branch
   * load-bearing rather than decorative.
   */
  @Test
  fun theTransportButtonOnAFailedBookIsNamedForWhatItDoes() {
    show(content(isPlaying = false, failure = PlaybackFailure.Server))

    composeRule.onNodeWithContentDescription(RETRY_PLAYBACK_LABEL).assertIsDisplayed()
    assertThat(countOfControl(PLAY_LABEL)).isZero()
  }

  /**
   * **Only one "Try again" on this screen**, and that is a decision rather than an accident: the
   * message deliberately passes no `onRetry`, because the transport row below it is permanently on
   * screen and its play button already re-prepares the player. Two affordances for one action, the
   * further of them from the thumb, is worse than one.
   */
  @Test
  fun theMessageOffersNoSecondRetryBesideTheTransportButton() {
    show(content(isPlaying = false, failure = PlaybackFailure.Unplayable))

    composeRule.onAllNodesWithText(RETRY_PLAYBACK_LABEL).assertCountEquals(0)
    assertThat(countOfControl(RETRY_PLAYBACK_LABEL)).isEqualTo(1)
  }

  /** The healthy screen grows no error and keeps its play label. */
  @Test
  fun aHealthyBookShowsNoErrorAndKeepsItsPlayLabel() {
    show(content(isPlaying = false))

    composeRule.onNodeWithContentDescription(PLAY_LABEL).assertIsDisplayed()
    for (failure in PlaybackFailure.entries) {
      composeRule.onAllNodesWithText(failure.message()).assertCountEquals(0)
    }
  }


  @Test
  fun theFiveTransportControlsDoNotFightOverTheSamePixels() {
    // Five controls across a phone in one row, which is the other direction this can go wrong:
    // the overlap check is on both axes, and horizontal crowding is what a five-across row risks.
    show(content())

    composeRule.assertEveryTapTargetIsBigEnough()
  }

  /** The two rows that wrap onto several lines, open at once, and the bookmarks under them. */
  @Test
  fun theOpenedRowsDoNotFightOverTheSamePixels() {
    show(content(bookmarks = bookmarks(), offersBookmarkUndo = true))

    scrollTo(bookmarksButtonLabel(2))
    composeRule.onNodeWithText(bookmarksButtonLabel(2)).performClick()
    scrollTo(SKIP_LENGTHS_LABEL)
    composeRule.onNodeWithText(SKIP_LENGTHS_LABEL).performClick()
    composeRule.assertEveryTapTargetIsBigEnough()

    scrollTo(SLEEP_TIMER_LABEL)
    composeRule.onNodeWithText(SLEEP_TIMER_LABEL).performClick()
    composeRule.assertEveryTapTargetIsBigEnough()

    scrollTo(NOTED_BOOKMARK)
    composeRule.assertEveryTapTargetIsBigEnough()
  }

  private companion object {
    const val CAST = "Cast"
    const val SPEAKER = "Kitchen"

    /** Two different lengths, neither of them the default. */
    const val SKIP_BACK_S = 10
    const val SKIP_FORWARD_S = 45

    /** What thirty seconds of the chapter take at the fixture's 1.5x. */
    const val CHAPTER_REMAINING_MS = 20_000L

    /** Ninety seconds in: three quarters of the first chapter, and no other ratio on this screen. */
    const val POSITION_IN_CHAPTER_MS = 90_000L

    /** What `SleepTimerRow` renders for a preset. Derived from the preset, never typed out. */
    fun presetLabel(presetMs: Long): String = "${presetMs / 60_000} min"
  }
}
