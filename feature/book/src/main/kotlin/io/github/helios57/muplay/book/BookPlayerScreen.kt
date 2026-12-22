package io.github.helios57.muplay.book

import android.provider.Settings
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.helios57.muplay.designsystem.component.Message
import io.github.helios57.muplay.designsystem.theme.BookVoice
import io.github.helios57.muplay.designsystem.theme.MuPlayIcons
import io.github.helios57.muplay.designsystem.theme.MuPlaySpacing
import io.github.helios57.muplay.designsystem.theme.MuPlayTimecode
import io.github.helios57.muplay.media.BookChapter
import io.github.helios57.muplay.media.SleepTimerController
import io.github.helios57.muplay.model.Bookmark
import io.github.helios57.muplay.model.SkipLengths
import io.github.helios57.muplay.model.SleepTimerRequest
import io.github.helios57.muplay.model.SleepTimerState
import kotlin.math.abs
import kotlinx.coroutines.launch

/**
 * The audiobook player -- a different instrument from `:feature:player`'s, not a mode of it.
 *
 * Next and previous mean **chapter**, a short skip back or forward matters more than a scrubber,
 * the speed control is used constantly, the sleep timer lives here, and the progress a
 * listener cares about is "three hours left in this book" rather than "1:42 of 4:03". Which of the
 * two players opens is decided in `:app` from `PlaybackState.isAudiobook` and nowhere else;
 * neither feature module knows the other exists.
 *
 * ### Three regions, and only the middle one scrolls
 *
 * **This screen used to be one `LazyColumn` with the transport as an `item` in it**, above the
 * chapter list. Scrolling to chapter twelve therefore scrolled play/pause off the top -- on the one
 * screen in this app that is used half asleep, in the dark, by somebody who wants to stop the
 * narrator and nothing else. It is now:
 *
 *  - a **header**: the cover, the two titles, the chapter counter, how much of the book is left,
 *    and the chapter's and the book's slider. Everything that answers "where am I". Fixed where
 *    the screen is tall enough for it, and the first item of the list where it is not -- see
 *    [pinsHeader];
 *  - a **scrolling middle**: speed, sleep timer, skip lengths, bookmarks and the chapter list.
 *    Everything that is a choice;
 *  - a **fixed transport**: the five controls, on their own surface at the bottom of the screen,
 *    where a thumb already is.
 *
 * `BookPlayerContentTest.theTransportStaysReachableWithTheChapterListScrolledToItsEnd` is the
 * falsification: it scrolls a thirty-chapter book to the last row and asserts play/pause is still
 * displayed, which is false of the old layout and true of this one.
 *
 * ### The controls are icons, and every label constant survived unchanged
 *
 * This file used to say that every control was a text button "which is this project's convention",
 * and that switching to icons meant `material-icons-extended`, which is banned. `:core:designsystem`
 * now draws the ten glyphs this app needs, including the two -- the wind-back and wind-forward
 * rings -- that were the reason for the banned artifact. So `PLAY_LABEL`, `PREVIOUS_CHAPTER_LABEL`,
 * `NEXT_CHAPTER_LABEL` and the rest are still the strings in `BookLabels.kt`, still not reworded,
 * and still the accessible name of the control they name: they are `contentDescription`s on icons
 * instead of the text of text buttons. A journey reads them with `onNodeWithContentDescription`
 * rather than `onNodeWithText`; that is a change of finder, not of contract.
 *
 * **The seconds inside the two skip buttons are drawn as text over the ring and carry no semantics
 * of their own** (`clearAndSetSemantics { }`). The listener chooses the lengths, so they cannot be
 * part of the drawing, and letting the digits describe themselves would make a screen reader say
 * "Back 30 seconds, 30".
 *
 * What is deliberately still text: the speed (`Speed 1.4x` -- no glyph carries a number), the sleep
 * timer's own button (while a timer runs the button **is** the countdown), the presets, the chapter
 * counter and the clocks.
 */
@Composable
fun BookPlayerScreen(
  modifier: Modifier = Modifier,
  castDeviceName: String? = null,
  castButton: @Composable () -> Unit = {},
  viewModel: BookPlayerViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  BookPlayerContent(
    state = state,
    onPlayPause = viewModel::playPause,
    onPreviousChapter = viewModel::previousChapter,
    onNextChapter = viewModel::nextChapter,
    onNudge = viewModel::nudge,
    onSpeed = viewModel::setSpeed,
    onChapter = viewModel::seekTo,
    onSleepPreset = { viewModel.startSleepTimer(SleepTimerRequest.Duration(it)) },
    onEndOfChapter = viewModel::endOfChapterTimer,
    onCancelTimer = viewModel::cancelSleepTimer,
    onExtendTimer = viewModel::extendSleepTimer,
    onSeekInChapter = viewModel::seekInChapter,
    onSeekBook = viewModel::seekBook,
    onSkipSilence = viewModel::setSkipSilence,
    onSkipLengths = viewModel::setSkipLengths,
    onAddBookmark = viewModel::beginBookmark,
    onSaveBookmark = viewModel::saveBookmark,
    onDiscardBookmark = viewModel::discardBookmark,
    onBookmark = viewModel::seekTo,
    onDeleteBookmark = viewModel::deleteBookmark,
    onUndoDeleteBookmark = viewModel::undoDeleteBookmark,
    coverArtUrl = viewModel::coverArtUrl,
    castDeviceName = castDeviceName,
    castButton = castButton,
    modifier = modifier,
  )
}

/**
 * [castDeviceName] is the speaker the book is on, or `null` for the phone, and [castButton] opens
 * the picker. `:app` supplies both, so that this module does not depend on `:feature:castpicker`:
 * the arrangement `:feature:player`'s `PlayerScreen` explains.
 *
 * On a speaker the speed and skip-silence controls give way to a line that says why. No speaker
 * takes a speed other than 1, and both controls would sit there and do nothing.
 */
@Composable
internal fun BookPlayerContent(
  state: BookPlayerUiState,
  onPlayPause: () -> Unit,
  onPreviousChapter: () -> Unit,
  onNextChapter: () -> Unit,
  onNudge: (Long) -> Unit,
  onSpeed: (Float) -> Unit,
  onChapter: (BookChapter) -> Unit,
  onSleepPreset: (Long) -> Unit,
  onEndOfChapter: () -> Unit,
  onCancelTimer: () -> Unit,
  onExtendTimer: () -> Unit,
  onSeekInChapter: (BookChapter?, Long) -> Unit,
  onSeekBook: (Long) -> Unit,
  onSkipSilence: (Boolean) -> Unit,
  onSkipLengths: (SkipLengths) -> Unit,
  onAddBookmark: () -> Unit,
  onSaveBookmark: (String) -> Unit,
  onDiscardBookmark: () -> Unit,
  onBookmark: (Bookmark) -> Unit,
  onDeleteBookmark: (Bookmark) -> Unit,
  onUndoDeleteBookmark: () -> Unit,
  coverArtUrl: suspend (String, Int) -> String,
  modifier: Modifier = Modifier,
  castDeviceName: String? = null,
  castButton: @Composable () -> Unit = {},
) {
  BookVoice {
    when (state) {
      BookPlayerUiState.NothingPlaying -> Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
      ) {
        Message(text = NOTHING_PLAYING_LABEL)
      }

      is BookPlayerUiState.Content -> BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        state.bookmarkDraftPlace?.let { place ->
          BookmarkDialog(place = place, onSave = onSaveBookmark, onDismiss = onDiscardBookmark)
        }
        val listState = rememberLazyListState()
        val scope = rememberCoroutineScope()
        var showsBookmarks by rememberSaveable { mutableStateOf(false) }
        val header = @Composable { modifier: Modifier ->
          Column(modifier = modifier) {
            NowReading(
              state = state,
              onSeekInChapter = onSeekInChapter,
              coverArtUrl = coverArtUrl,
              castButton = castButton,
            )
            BookScrubber(state = state, onSeekBook = onSeekBook)
          }
        }
        val headerIsPinned = pinsHeader(maxHeight.value, LocalDensity.current.fontScale)

        Column {
          if (headerIsPinned) header(Modifier.padding(horizontal = MuPlaySpacing.gutter))

          LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(
              start = MuPlaySpacing.gutter,
              end = MuPlaySpacing.gutter,
              bottom = MuPlaySpacing.md,
            ),
          ) {
            // **First in the list, above everything, and inside the scrolling region.**
            //
            // The transport row below is pinned outside this `LazyColumn`, so putting the message
            // here costs it no height and cannot push it off a short screen -- the failure mode
            // `LibraryScreen` was fixed for in this same batch. First rather than anywhere else
            // because a listener whose book has stopped is looking at the top of the screen.
            state.failure?.let { failure ->
              item(key = "failure") {
                // **No `onRetry`.** `Message`'s retry parameter is nullable precisely so a caller
                // can say "there is nothing useful to add here", and this is that case: the
                // transport row three inches below is permanently on screen and its play button
                // already re-prepares the player. A second "Try again" would be two affordances
                // for one action, and the one further from the thumb.
                Message(text = failure.message())
              }
            }
            if (!headerIsPinned) item(key = "header") { header(Modifier) }
            if (castDeviceName == null) {
              item(key = "speed") {
                SpeedStepper(
                  speed = state.speed,
                  onSpeed = onSpeed,
                  modifier = Modifier.fillMaxWidth().padding(bottom = MuPlaySpacing.md),
                )
              }
              item(key = "silence") {
                SkipSilenceRow(checked = state.skipSilence, onCheckedChange = onSkipSilence)
              }
            } else {
              item(key = "speaker") {
                Text(
                  text = playingOnLabel(castDeviceName),
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.padding(bottom = MuPlaySpacing.md),
                )
              }
            }
            item(key = "timer") {
              SleepTimerRow(
                timer = state.sleepTimer,
                onPreset = onSleepPreset,
                onEndOfChapter = onEndOfChapter,
                onCancel = onCancelTimer,
                onExtend = onExtendTimer,
                modifier = Modifier.padding(bottom = MuPlaySpacing.sm),
              )
            }
            item(key = "skips") {
              SkipLengthsRow(
                lengths = state.skipLengths,
                onLengths = onSkipLengths,
                modifier = Modifier.padding(bottom = MuPlaySpacing.sm),
              )
            }
            item(key = "bookmarks") {
              BookmarkButtons(
                count = state.bookmarks.size,
                onAdd = onAddBookmark,
                onToggleList = { showsBookmarks = !showsBookmarks },
              )
            }
            if (state.offersBookmarkUndo) {
              item(key = "undo") { BookmarkUndoRow(onUndoDeleteBookmark) }
            }
            if (showsBookmarks) {
              bookmarkItems(
                rows = state.bookmarks,
                onOpen = onBookmark,
                onDelete = onDeleteBookmark,
              )
            }
            // Last, and nothing may go under them: `chapterItemIndex` counts from the end.
            if (state.chapters.isNotEmpty()) {
              item(key = "chapters") {
                ChaptersHeader(
                  showsCurrent = state.currentChapter != null,
                  onShowCurrent = {
                    scope.launch {
                      listState.scrollToItem(
                        chapterItemIndex(
                          totalItems = listState.layoutInfo.totalItemsCount,
                          chapterCount = state.chapterCount,
                          chapterNumber = state.chapterNumber,
                        ),
                      )
                    }
                  },
                )
              }
            }
            items(state.chapters, key = { it.index }) { chapter ->
              ChapterRow(
                chapter = chapter,
                // `chapterNumber` is one-based, `BookChapter.index` is not -- `chapterRowLabel`
                // makes the same `+ 1` for the same reason. Lighting the row a listener is inside
                // is what makes a pinned list worth pinning: it answers "which one is this" without
                // a wait.
                isCurrent = chapter.index == state.chapterNumber - 1,
                onClick = { onChapter(chapter) },
              )
            }
          }

          Transport(
            isPlaying = state.isPlaying,
            hasFailed = state.failure != null,
            skipLengths = state.skipLengths,
            onPlayPause = onPlayPause,
            onPreviousChapter = onPreviousChapter,
            onNextChapter = onNextChapter,
            onNudge = onNudge,
          )
        }
      }
    }
  }
}

/**
 * The top of the screen: what is playing, and how much of it is left.
 *
 * **`formatRemaining` is set in `displaySmall`, in the audiobook amber, and it is the largest thing
 * on the screen.** That is the one deliberate piece of typographic weight in this module. "3 h 12 m
 * left" is the readout this whole application exists to keep honest -- a music player has no
 * equivalent of it -- and until this pass it was `labelMedium`, the same size as the chapter
 * counter, sharing a row with the chapter clock. The scale in `Type.kt` had a `displaySmall` in it
 * from the day it was written and no call site anywhere in the app; this is the number that earns
 * it.
 *
 * The chapter clock underneath stays small, monospaced and muted: it ticks once a second and is
 * read on purpose, not at a glance.
 */
@Composable
private fun NowReading(
  state: BookPlayerUiState.Content,
  onSeekInChapter: (BookChapter?, Long) -> Unit,
  coverArtUrl: suspend (String, Int) -> String,
  castButton: @Composable () -> Unit,
) {
  Column(
    modifier = Modifier.fillMaxWidth().padding(top = MuPlaySpacing.lg),
    verticalArrangement = Arrangement.spacedBy(MuPlaySpacing.md),
  ) {
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
      BookCover(
        coverArtId = state.coverArtId,
        sizePx = COVER_PLAYER_PX,
        contentDescription = BOOK_COVER_LABEL,
        urlProvider = coverArtUrl,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.size(COVER_PLAYER_DP.dp),
      )
      Box(modifier = Modifier.align(Alignment.TopEnd)) { castButton() }
    }

    Column(verticalArrangement = Arrangement.spacedBy(MuPlaySpacing.xs)) {
      Text(
        text = state.bookTitle,
        style = MaterialTheme.typography.titleLarge,
        maxLines = TITLE_LINES,
        overflow = TextOverflow.Ellipsis,
        // The screen's subject, so TalkBack's "next heading" lands on it.
        modifier = Modifier.semantics { heading() },
      )
      // The chapter is the audiobook voice: the shelf, this line and "how much is left" are
      // the three places a listener looks, and they are the three things lit in `tertiary`.
      Text(
        text = state.chapterTitle,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.tertiary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      // Only once chapters are known. "Chapter 0 of 0" on a book whose extraction has not
      // returned is worse than saying nothing.
      if (state.chapterCount > 0) {
        Text(
          text = chapterCounterLabel(state.chapterNumber, state.chapterCount),
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }

    Column {
      Text(
        text = formatRemaining(state.bookRemainingMs),
        style = MaterialTheme.typography.displaySmall,
        color = MaterialTheme.colorScheme.tertiary,
        maxLines = 1,
      )
      ChapterScrubber(state = state, onSeekInChapter = onSeekInChapter)
    }
  }
}

/**
 * **The chapter, draggable.** This was a bar that could only be looked at, so the way back to a
 * sentence two minutes ago was four taps on the skip button. See [ChapterDrag] for what happens
 * when the chapter ends under the finger.
 */
@Composable
private fun ChapterScrubber(
  state: BookPlayerUiState.Content,
  onSeekInChapter: (BookChapter?, Long) -> Unit,
) {
  var drag by remember { mutableStateOf<ChapterDrag?>(null) }
  val positionMs = drag?.positionMs ?: state.positionInChapterMs
  val durationMs = drag?.durationMs ?: state.chapterDurationMs
  PositionSlider(
    label = CHAPTER_SCRUBBER_LABEL,
    fraction = drag?.fraction ?: fractionOf(positionMs, durationMs),
    enabled = durationMs > 0L,
    onDrag = { fraction ->
      drag = drag?.copy(fraction = fraction)
        ?: ChapterDrag(state.currentChapter, state.chapterDurationMs, fraction)
    },
    onRelease = {
      drag?.let { onSeekInChapter(it.chapter, it.positionMs) }
      drag = null
    },
  )
  Row(modifier = Modifier.fillMaxWidth()) {
    // One string rather than two nodes: it reads as a fraction ("where I am, out of how
    // long this chapter is"), and the journey asserts the whole sentence.
    SliderClock(
      text = "${formatClock(positionMs)} / ${formatClock(durationMs)}",
      modifier = Modifier.weight(1f),
    )
    SliderClock(text = chapterRemainingLabel(state.chapterRemainingMs))
  }
}

/**
 * **The whole book, draggable.** The slider above it is the chapter, and on a book of fifty files
 * the only way to move further was one chapter at a time. This slider
 * is the book from its first second to its last, across files -- `BookTimeline.locate` turns the
 * point into a file and an offset.
 *
 * The thumb follows the finger while dragging and seeks once, on release: seeking on every
 * `onValueChange` would issue a seek per frame and make the audio stutter under the finger.
 * Hidden without a timeline (chapters unread), because there is no book length to drag along.
 */
@Composable
private fun BookScrubber(state: BookPlayerUiState.Content, onSeekBook: (Long) -> Unit) {
  if (state.chapters.isEmpty() || state.bookDurationMs <= 0L) return
  var dragged by remember { mutableStateOf<Float?>(null) }
  val positionMs = dragged?.let { positionAt(it, state.bookDurationMs) } ?: state.bookPositionMs
  Column {
    PositionSlider(
      label = BOOK_SCRUBBER_LABEL,
      fraction = dragged ?: fractionOf(positionMs, state.bookDurationMs),
      enabled = true,
      onDrag = { dragged = it },
      onRelease = {
        dragged?.let { onSeekBook(positionAt(it, state.bookDurationMs)) }
        dragged = null
      },
    )
    Row(modifier = Modifier.fillMaxWidth()) {
      SliderClock(text = formatClock(positionMs), modifier = Modifier.weight(1f))
      SliderClock(text = formatClock(state.bookDurationMs))
    }
  }
}

/**
 * The two sliders' shared look.
 *
 * **The track is `outlineVariant`, not `surfaceVariant`, and the difference is measured.** Light
 * `surfaceVariant` (`#DBE5E1`) on the light surface (`#FBF9F5`) is **1.22:1** -- a track a sighted
 * user cannot find, so how much of the chapter is left is invisible. `outlineVariant` (`#BFC9C5`)
 * is **1.61:1**. `PlayerScreen`'s seek bar made exactly this trade and carries the full working. In
 * dark the two roles are the same `#3F4946`, so nothing there changes. The fill stays clear of the
 * track either way: `tertiary` on `outlineVariant` is 3.80:1 light and 5.55:1 dark, against the 3:1
 * WCAG 1.4.11 asks of the boundary that carries the value.
 */
@Composable
private fun PositionSlider(
  label: String,
  fraction: Float,
  enabled: Boolean,
  onDrag: (Float) -> Unit,
  onRelease: () -> Unit,
) {
  Slider(
    value = fraction,
    onValueChange = onDrag,
    onValueChangeFinished = onRelease,
    enabled = enabled,
    colors = SliderDefaults.colors(
      thumbColor = MaterialTheme.colorScheme.tertiary,
      activeTrackColor = MaterialTheme.colorScheme.tertiary,
      inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant,
    ),
    modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
  )
}

@Composable
private fun SliderClock(text: String, modifier: Modifier = Modifier) {
  Text(
    text = text,
    style = MaterialTheme.typography.labelSmall.merge(MuPlayTimecode),
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = modifier,
  )
}

/**
 * The five controls, pinned to the bottom of the screen.
 *
 * **One row, five controls, in the order a thumb expects them**: chapter back, skip back, play,
 * skip forward, chapter next. This used to be two rows -- chapters above, nudges and play below
 * -- which put the two most-used controls in different places and made the play button the same
 * size as everything else. Five icons fit across a 360dp phone with room to spare; five *words*
 * never did.
 *
 * Its own [Surface] in `surfaceContainer` rather than a rule above it: a control deck that is a
 * different tone from the page separates itself, and this file already spends its one rule on the
 * shelf's eyebrows.
 *
 * **Play/pause is `tertiary`.** The palette's whole thesis is that `primary` is the music voice and
 * `tertiary` the audiobook one, and until this pass the biggest, most-pressed control on the
 * audiobook player was drawn in the music colour by default -- `FilledIconButton` fills with
 * `primary` unless told otherwise, and the two nudges beside it tinted themselves
 * `secondaryContainer` for the same reason. Three unnamed defaults, all of them the wrong lamp.
 */
@Composable
private fun Transport(
  isPlaying: Boolean,
  hasFailed: Boolean,
  skipLengths: SkipLengths,
  onPlayPause: () -> Unit,
  onPreviousChapter: () -> Unit,
  onNextChapter: () -> Unit,
  onNudge: (Long) -> Unit,
) {
  Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = MuPlaySpacing.sm, vertical = MuPlaySpacing.md),
      horizontalArrangement = Arrangement.SpaceEvenly,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      ChapterButton(MuPlayIcons.SkipPrevious, PREVIOUS_CHAPTER_LABEL, onPreviousChapter)
      NudgeButton(
        icon = MuPlayIcons.RotateBack,
        label = skipBackLabel(skipLengths.backSeconds),
        seconds = skipLengths.backSeconds,
        onClick = { onNudge(-skipLengths.backMs) },
      )
      PlayPauseButton(isPlaying = isPlaying, hasFailed = hasFailed, onClick = onPlayPause)
      NudgeButton(
        icon = MuPlayIcons.RotateForward,
        label = skipForwardLabel(skipLengths.forwardSeconds),
        seconds = skipLengths.forwardSeconds,
        onClick = { onNudge(skipLengths.forwardMs) },
      )
      ChapterButton(MuPlayIcons.SkipNext, NEXT_CHAPTER_LABEL, onNextChapter)
    }
  }
}

/**
 * The one control a thumb finds without looking, and the one that changes what it means.
 *
 * The glyph swap is a **dip and return on a single node**: `phase` runs 0..1 with the state, and
 * the scale is derived from how far it is from either end, so the icon shrinks through the swap and
 * comes back. It is deliberately not a `Crossfade` or an `AnimatedContent`, and the reason is not
 * taste -- both of those hold the outgoing *and* the incoming child in the tree for the length of
 * the transition, which would put two transport glyphs on screen at once. `JourneyNavigation`'s
 * `pausePlayback` in `:app` asserts that exactly one pause control exists before it presses
 * anything, and this file has no business making that assertion race a frame clock.
 *
 * The `contentDescription` and the vector both come straight from [isPlaying] rather than from
 * `phase`: what the accessibility tree says is what the state is, with no window in which it is
 * mid-word.
 */
@Composable
private fun PlayPauseButton(isPlaying: Boolean, hasFailed: Boolean, onClick: () -> Unit) {
  val phase = if (motionEnabled()) {
    val animated by animateFloatAsState(
      targetValue = if (isPlaying) 1f else 0f,
      animationSpec = tween(GLYPH_DIP_MS),
      label = "playPausePhase",
    )
    animated
  } else {
    // Not "animate to a duration of zero": with motion off the animation is not in the tree at all,
    // so there is nothing pending for a test or a screen reader to catch mid-flight.
    if (isPlaying) 1f else 0f
  }
  // 1 at either end, 0 half way -- so `scale` is full at rest in both states and pinched during
  // the swap, whichever direction it is going.
  val settled = abs(2f * phase - 1f)
  val scale = 1f - GLYPH_DIP * (1f - settled)

  FilledIconButton(
    onClick = onClick,
    modifier = Modifier.size(MuPlaySpacing.transportPrimary),
    colors = IconButtonDefaults.filledIconButtonColors(
      containerColor = MaterialTheme.colorScheme.tertiary,
      contentColor = MaterialTheme.colorScheme.onTertiary,
    ),
  ) {
    Icon(
      imageVector = if (isPlaying) MuPlayIcons.Pause else MuPlayIcons.Play,
      // On a failed player this button **retries** -- `BookPlayerViewModel.playPause` re-prepares
      // rather than calling `play()` into a `STATE_IDLE` player, which does nothing -- so its
      // accessible name has to say so. A listener told "Play" who then hears silence has been
      // misled by the label as well as by the app.
      contentDescription = when {
        hasFailed -> RETRY_PLAYBACK_LABEL
        isPlaying -> PAUSE_LABEL
        else -> PLAY_LABEL
      },
      modifier = Modifier
        .size(PRIMARY_GLYPH_DP.dp)
        .graphicsLayer {
          scaleX = scale
          scaleY = scale
        },
    )
  }
}

/** Chapter back and forward: the quietest pair, at the ends of the row. */
@Composable
private fun ChapterButton(icon: ImageVector, label: String, onClick: () -> Unit) {
  IconButton(
    onClick = onClick,
    colors = IconButtonDefaults.iconButtonColors(
      contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ),
  ) {
    Icon(icon, contentDescription = label, modifier = Modifier.size(CHAPTER_GLYPH_DP.dp))
  }
}

/**
 * A skip of a few seconds: the ring, with how many drawn inside it.
 *
 * The numerals are a `Text` with [clearAndSetSemantics], so the control has exactly one accessible
 * name rather than a name plus a loose "30".
 *
 * `tertiaryContainer`, for the reason [Transport] gives: `FilledTonalIconButton`'s default is
 * `secondaryContainer`, which is the music voice spoken quietly, and these two sit either side of
 * the amber play button.
 */
@Composable
private fun NudgeButton(icon: ImageVector, label: String, seconds: Int, onClick: () -> Unit) {
  FilledTonalIconButton(
    onClick = onClick,
    modifier = Modifier.size(MuPlaySpacing.transportSecondary),
    colors = IconButtonDefaults.filledTonalIconButtonColors(
      containerColor = MaterialTheme.colorScheme.tertiaryContainer,
      contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
    ),
  ) {
    Box(contentAlignment = Alignment.Center) {
      Icon(icon, contentDescription = label, modifier = Modifier.size(NUDGE_GLYPH_DP.dp))
      Text(
        text = seconds.toString(),
        style = MaterialTheme.typography.labelSmall,
        modifier = Modifier.clearAndSetSemantics { },
      )
    }
  }
}

/**
 * One chapter, at least [MuPlaySpacing.minTouchTarget] tall.
 *
 * The row used to be a bare `Text` with 12dp of vertical padding, which measures about 44dp -- under
 * the 48dp Android's own accessibility guidance and Material's `minimumInteractiveComponentSize`
 * both name, on a list somebody scrolls in the dark. `heightIn` is outside `clickable` so the
 * ripple and the hit rectangle are the tall one, not the text's own box.
 */
@Composable
private fun ChapterRow(chapter: BookChapter, isCurrent: Boolean, onClick: () -> Unit) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = MuPlaySpacing.minTouchTarget)
      .clickable(onClick = onClick)
      // The colour below says it to somebody who can see it. This says it to TalkBack.
      .semantics { if (isCurrent) selected = true }
      .padding(vertical = MuPlaySpacing.xs),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = chapterRowLabel(chapter),
      style = MaterialTheme.typography.bodyMedium,
      color = if (isCurrent) {
        MaterialTheme.colorScheme.tertiary
      } else {
        MaterialTheme.colorScheme.onSurface
      },
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

/**
 * The sleep timer, and **the layout defect an earlier pass came here to fix.**
 *
 * `SleepTimerRow` used to put the six presets and `End of chapter` into a plain, non-scrolling
 * `Row`. Seven controls is wider than any phone, so the last of them were clipped off the right
 * edge and could not be tapped at all. `BookPlayerContentTest` recorded that in its own prose --
 * it asserted `assertExists` rather than `assertIsDisplayed`, and reached `End of chapter` through
 * `performSemanticsAction(OnClick)` because `performClick` refuses a node that is not displayed,
 * with a comment saying the answer on a real phone was "very likely no". It was: on `muplay37`
 * (411dp wide) the row needs about 560dp.
 *
 * A `FlowRow` fixes it by **wrapping** rather than by scrolling, and the difference matters here.
 * A horizontally scrolling row hides options behind a gesture nobody knows to make; wrapping shows
 * a half-asleep listener all seven at once, which is the entire job of this control. Those tests
 * now assert `assertIsDisplayed` and use a real `performClick`, so they fail against the old
 * layout and pass against this one.
 *
 * Chips rather than buttons, and Material's chips are 32dp tall -- but `Surface`'s
 * `minimumInteractiveComponentSize` still gives each one a 48dp touch target, which is why the
 * vertical spacing below is [MuPlaySpacing.md] rather than [MuPlaySpacing.sm]: at 8dp the
 * neighbouring rows' touch targets would overlap.
 *
 * [animateContentSize] on the container, not on the `FlowRow`: the `FlowRow` does not *resize* when
 * the presets appear, it stops existing, and it is this column that grows and shrinks around it.
 * The animation is skipped entirely under reduced motion -- see [motionEnabled].
 */
@Composable
private fun SleepTimerRow(
  timer: SleepTimerState,
  onPreset: (Long) -> Unit,
  onEndOfChapter: () -> Unit,
  onCancel: () -> Unit,
  onExtend: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var open by rememberSaveable { mutableStateOf(false) }
  Column(
    modifier = modifier.then(if (motionEnabled()) Modifier.animateContentSize() else Modifier),
    verticalArrangement = Arrangement.spacedBy(MuPlaySpacing.md),
  ) {
    Row(
      horizontalArrangement = Arrangement.spacedBy(MuPlaySpacing.sm),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      // While a timer runs the button **is** the countdown, so how long is left is visible without
      // opening anything -- which is the whole affordance for somebody half asleep.
      OutlinedButton(onClick = { open = !open }) {
        Icon(
          MuPlayIcons.Moon,
          contentDescription = null,
          modifier = Modifier.size(INLINE_GLYPH_DP.dp),
        )
        Text(
          text = if (timer is SleepTimerState.Running) formatClock(timer.remainingMs) else SLEEP_TIMER_LABEL,
          modifier = Modifier.padding(start = MuPlaySpacing.sm),
        )
      }
      if (timer is SleepTimerState.Running) {
        // Both beside the countdown and neither behind it: this is pressed by somebody who heard
        // the voice begin to fade and is not asleep yet.
        TextButton(
          onClick = onExtend,
          modifier = Modifier.semantics { contentDescription = EXTEND_TIMER_DESCRIPTION },
        ) {
          Text(EXTEND_TIMER_LABEL)
        }
        IconButton(onClick = onCancel) {
          Icon(MuPlayIcons.Close, contentDescription = CANCEL_TIMER_LABEL)
        }
      }
    }
    if (open) {
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(MuPlaySpacing.sm),
        verticalArrangement = Arrangement.spacedBy(MuPlaySpacing.md),
        modifier = Modifier.fillMaxWidth(),
      ) {
        // `SleepTimerController.PRESETS`, not a list typed out here: the controller owns what a
        // preset is, and a second list is a second answer that drifts.
        SleepTimerController.PRESETS.forEach { preset ->
          SuggestionChip(
            onClick = {
              onPreset(preset)
              open = false
            },
            label = { Text("${preset / 60_000} min") },
          )
        }
        SuggestionChip(
          onClick = {
            onEndOfChapter()
            open = false
          },
          label = { Text(END_OF_CHAPTER_LABEL) },
        )
      }
    }
  }
}

/**
 * How far the two skip buttons go. Behind a button, as the sleep timer's choices are: it is set
 * once and then left alone.
 */
@Composable
private fun SkipLengthsRow(
  lengths: SkipLengths,
  onLengths: (SkipLengths) -> Unit,
  modifier: Modifier = Modifier,
) {
  var open by rememberSaveable { mutableStateOf(false) }
  Column(
    modifier = modifier.then(if (motionEnabled()) Modifier.animateContentSize() else Modifier),
    verticalArrangement = Arrangement.spacedBy(MuPlaySpacing.sm),
  ) {
    OutlinedButton(onClick = { open = !open }) {
      Icon(
        MuPlayIcons.RotateForward,
        contentDescription = null,
        modifier = Modifier.size(INLINE_GLYPH_DP.dp),
      )
      Text(SKIP_LENGTHS_LABEL, modifier = Modifier.padding(start = MuPlaySpacing.sm))
    }
    if (open) {
      SkipChoices(SKIP_BACK_HEADING, lengths.backSeconds) {
        onLengths(lengths.copy(backSeconds = it))
      }
      SkipChoices(SKIP_FORWARD_HEADING, lengths.forwardSeconds) {
        onLengths(lengths.copy(forwardSeconds = it))
      }
    }
  }
}

/** Stays open after a choice, unlike the timer's: there are two of these to set. */
@Composable
private fun SkipChoices(heading: String, chosen: Int, onChoose: (Int) -> Unit) {
  Text(
    text = heading,
    style = MaterialTheme.typography.labelMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
  FlowRow(
    horizontalArrangement = Arrangement.spacedBy(MuPlaySpacing.sm),
    // `md`, for the reason [SleepTimerRow] gives.
    verticalArrangement = Arrangement.spacedBy(MuPlaySpacing.md),
    modifier = Modifier.fillMaxWidth(),
  ) {
    SkipLengths.CHOICES.forEach { seconds ->
      FilterChip(
        selected = seconds == chosen,
        onClick = { onChoose(seconds) },
        label = { Text(skipChoiceLabel(seconds)) },
        colors = bookChipColors(),
        modifier = Modifier.semantics {
          contentDescription = skipChoiceDescription(heading, seconds)
        },
      )
    }
  }
}

/** Mark this place, and see the places already marked. */
@Composable
private fun BookmarkButtons(count: Int, onAdd: () -> Unit, onToggleList: () -> Unit) {
  FlowRow(
    horizontalArrangement = Arrangement.spacedBy(MuPlaySpacing.sm),
    verticalArrangement = Arrangement.spacedBy(MuPlaySpacing.sm),
    modifier = Modifier.fillMaxWidth(),
  ) {
    OutlinedButton(onClick = onAdd) {
      Icon(
        MuPlayIcons.Plus,
        contentDescription = null,
        modifier = Modifier.size(INLINE_GLYPH_DP.dp),
      )
      Text(ADD_BOOKMARK_LABEL, modifier = Modifier.padding(start = MuPlaySpacing.sm))
    }
    if (count > 0) {
      TextButton(onClick = onToggleList) { Text(bookmarksButtonLabel(count)) }
    }
  }
}

/**
 * The jump to the current chapter is a button and not something the list does by itself. A list
 * that moves whenever a chapter ends moves under a finger that is about to choose another one.
 */
@Composable
private fun ChaptersHeader(showsCurrent: Boolean, onShowCurrent: () -> Unit) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier
      .fillMaxWidth()
      .padding(top = MuPlaySpacing.sm)
      .heightIn(min = MuPlaySpacing.minTouchTarget),
  ) {
    Text(
      text = CHAPTERS_HEADING,
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.weight(1f).semantics { heading() },
    )
    if (showsCurrent) {
      TextButton(onClick = onShowCurrent) { Text(SHOW_CURRENT_CHAPTER_LABEL) }
    }
  }
}

/** The audiobook voice for a chip that is on, which [BookVoice] does not reach. */
@Composable
internal fun bookChipColors() = FilterChipDefaults.filterChipColors(
  selectedContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
  selectedLabelColor = MaterialTheme.colorScheme.onTertiaryContainer,
)

/**
 * Whether this device wants motion at all.
 *
 * Android's accessibility "Remove animations" setting -- and developer options' animator scale --
 * both write `Settings.Global.ANIMATOR_DURATION_SCALE`, and `0` there is a user saying "no". Read
 * once per composition rather than trusted to the framework: Compose scales its own durations from
 * the same global, but a *duration* of zero still puts an animation in the tree for a frame, and
 * this file would rather the animation not exist. `remember`ed on the resolver, because it is a
 * device setting and not a per-frame one.
 *
 * Measured on `muplay37`: `adb shell settings get global animator_duration_scale` is **0**, so the
 * whole device tier runs with both of this screen's animations switched off and neither of them can
 * influence a test result.
 */
@Composable
private fun motionEnabled(): Boolean {
  val resolver = LocalContext.current.contentResolver
  return remember(resolver) {
    Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, FULL_MOTION) > 0f
  }
}

/** The biggest cover this app asks for; it fills most of the header. */
private const val COVER_PLAYER_PX = 512
private const val COVER_PLAYER_DP = 180
private const val TITLE_LINES = 2
private const val PRIMARY_GLYPH_DP = 32
private const val CHAPTER_GLYPH_DP = 26
private const val NUDGE_GLYPH_DP = 34
private const val INLINE_GLYPH_DP = 18

/** The play/pause pinch: how long, and how far in. Short enough to read as one press. */
private const val GLYPH_DIP_MS = 180
private const val GLYPH_DIP = 0.28f

/** What `ANIMATOR_DURATION_SCALE` reads when nobody has touched it. */
private const val FULL_MOTION = 1f
