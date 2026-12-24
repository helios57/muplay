package io.github.helios57.nitrosonic.book

import android.provider.Settings
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.helios57.nitrosonic.designsystem.component.Message
import io.github.helios57.nitrosonic.designsystem.component.ScreenHeader
import io.github.helios57.nitrosonic.designsystem.theme.BookVoice
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicIcons
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicTimecode
import io.github.helios57.nitrosonic.media.BookChapter
import io.github.helios57.nitrosonic.model.Bookmark
import io.github.helios57.nitrosonic.model.SkipLengths
import io.github.helios57.nitrosonic.model.SleepTimerRequest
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
 *  - a **scrolling middle**: [BookTools] and the chapter list. Everything that is a choice;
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
 * What is deliberately still text: the tools, the chapter counter and the clocks.
 */
@Composable
fun BookPlayerScreen(
  onBack: () -> Unit,
  modifier: Modifier = Modifier,
  castDeviceName: String? = null,
  castButton: @Composable () -> Unit = {},
  viewModel: BookPlayerViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  BookPlayerContent(
    state = state,
    onBack = onBack,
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
  onBack: () -> Unit,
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
    Column(modifier = modifier.fillMaxSize()) {
      ScreenHeader(
        // The book's title stands below, larger than a header would say it.
        title = null,
        onBack = onBack,
        backIcon = NitrosonicIcons.ChevronDown,
        backLabel = CLOSE_PLAYER_LABEL,
        actions = { if (state is BookPlayerUiState.Content) castButton() },
      )
      when (state) {
        BookPlayerUiState.NothingPlaying -> Box(
          modifier = Modifier.fillMaxSize(),
          contentAlignment = Alignment.Center,
        ) {
          Message(text = NOTHING_PLAYING_LABEL)
        }

        is BookPlayerUiState.Content -> BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
          state.bookmarkDraftPlace?.let { place ->
            BookmarkDialog(place = place, onSave = onSaveBookmark, onDismiss = onDiscardBookmark)
          }
          val listState = rememberLazyListState()
          val scope = rememberCoroutineScope()
          var showsBookmarks by rememberSaveable { mutableStateOf(false) }
          val header = @Composable { modifier: Modifier ->
            Column(modifier = modifier) {
              NowReading(state = state, onSeekInChapter = onSeekInChapter, coverArtUrl = coverArtUrl)
              BookScrubber(state = state, onSeekBook = onSeekBook)
            }
          }
          val headerIsPinned = pinsHeader(maxHeight.value, LocalDensity.current.fontScale)

          Column {
            if (headerIsPinned) header(Modifier.padding(horizontal = NitrosonicSpacing.gutter))

            LazyColumn(
              state = listState,
              modifier = Modifier.weight(1f),
              contentPadding = PaddingValues(
                start = NitrosonicSpacing.gutter,
                end = NitrosonicSpacing.gutter,
                bottom = NitrosonicSpacing.md,
              ),
            ) {
              // First, because a listener whose book has stopped looks at the top. In the list, so
              // that on a short screen it takes no height from the transport.
              state.failure?.let { failure ->
                item(key = "failure") {
                  // No `onRetry`: the play button below is on screen for good and does it already.
                  Message(text = failure.message())
                }
              }
              if (!headerIsPinned) item(key = "header") { header(Modifier) }
              item(key = "tools") {
                BookTools(
                  state = state,
                  canChangeSpeed = castDeviceName == null,
                  onSpeed = onSpeed,
                  onSkipSilence = onSkipSilence,
                  onSleepPreset = onSleepPreset,
                  onEndOfChapter = onEndOfChapter,
                  onCancelTimer = onCancelTimer,
                  onExtendTimer = onExtendTimer,
                  onSkipLengths = onSkipLengths,
                  onAddBookmark = onAddBookmark,
                  onToggleBookmarks = { showsBookmarks = !showsBookmarks },
                )
              }
              if (castDeviceName != null) {
                item(key = "speaker") {
                  Text(
                    text = playingOnLabel(castDeviceName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = NitrosonicSpacing.xs),
                  )
                }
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
                  // `chapterNumber` is one-based, `BookChapter.index` is not.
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
) {
  Column(
    modifier = Modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.md),
  ) {
    // Side by side and not one above the other: a cover the width of the screen left no room for a
    // chapter.
    Row(
      horizontalArrangement = Arrangement.spacedBy(NitrosonicSpacing.lg),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      BookCover(
        coverArtId = state.coverArtId,
        sizePx = COVER_PLAYER_PX,
        contentDescription = BOOK_COVER_LABEL,
        urlProvider = coverArtUrl,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.size(COVER_PLAYER_DP.dp),
      )
      Column(
        verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.xs),
        modifier = Modifier.weight(1f),
      ) {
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
          maxLines = TITLE_LINES,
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
    style = MaterialTheme.typography.labelSmall.merge(NitrosonicTimecode),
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
        .padding(horizontal = NitrosonicSpacing.sm, vertical = NitrosonicSpacing.md),
      horizontalArrangement = Arrangement.SpaceEvenly,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      ChapterButton(NitrosonicIcons.SkipPrevious, PREVIOUS_CHAPTER_LABEL, onPreviousChapter)
      NudgeButton(
        icon = NitrosonicIcons.RotateBack,
        label = skipBackLabel(skipLengths.backSeconds),
        seconds = skipLengths.backSeconds,
        onClick = { onNudge(-skipLengths.backMs) },
      )
      PlayPauseButton(isPlaying = isPlaying, hasFailed = hasFailed, onClick = onPlayPause)
      NudgeButton(
        icon = NitrosonicIcons.RotateForward,
        label = skipForwardLabel(skipLengths.forwardSeconds),
        seconds = skipLengths.forwardSeconds,
        onClick = { onNudge(skipLengths.forwardMs) },
      )
      ChapterButton(NitrosonicIcons.SkipNext, NEXT_CHAPTER_LABEL, onNextChapter)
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
    modifier = Modifier.size(NitrosonicSpacing.transportPrimary),
    colors = IconButtonDefaults.filledIconButtonColors(
      containerColor = MaterialTheme.colorScheme.tertiary,
      contentColor = MaterialTheme.colorScheme.onTertiary,
    ),
  ) {
    Icon(
      imageVector = if (isPlaying) NitrosonicIcons.Pause else NitrosonicIcons.Play,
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
    modifier = Modifier.size(NitrosonicSpacing.transportSecondary),
    colors = IconButtonDefaults.filledTonalIconButtonColors(
      containerColor = MaterialTheme.colorScheme.tertiaryContainer,
      contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
    ),
  ) {
    Box(contentAlignment = Alignment.Center) {
      Icon(icon, contentDescription = label, modifier = Modifier.size(NUDGE_GLYPH_DP.dp))
      Text(
        text = seconds.toString(),
        // Part of the drawing, so not in sp: large text ran into its ring. As in the mini player.
        style = MaterialTheme.typography.labelSmall.copy(
          fontSize = with(LocalDensity.current) { NUDGE_SECONDS_DP.dp.toSp() },
        ),
        modifier = Modifier.clearAndSetSemantics { },
      )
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
      .padding(top = NitrosonicSpacing.sm)
      .heightIn(min = NitrosonicSpacing.minTouchTarget),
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

private const val COVER_PLAYER_PX = 384
private const val COVER_PLAYER_DP = 112
private const val TITLE_LINES = 2
private const val PRIMARY_GLYPH_DP = 32
private const val CHAPTER_GLYPH_DP = 26
private const val NUDGE_GLYPH_DP = 34
private const val NUDGE_SECONDS_DP = 11

/** The play/pause pinch: how long, and how far in. Short enough to read as one press. */
private const val GLYPH_DIP_MS = 180
private const val GLYPH_DIP = 0.28f

/** What `ANIMATOR_DURATION_SCALE` reads when nobody has touched it. */
private const val FULL_MOTION = 1f
