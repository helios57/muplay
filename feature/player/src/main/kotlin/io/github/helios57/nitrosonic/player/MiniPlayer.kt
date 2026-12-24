package io.github.helios57.nitrosonic.player

import io.github.helios57.nitrosonic.media.PlaybackState

import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicIcons
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing

/**
 * The bar above the library. Occupies **nothing at all** when nothing is playing — an empty bar
 * taking 64dp off a browse screen is worse than no bar.
 *
 * Three things it does that a "now playing" strip usually does not, and each of them is a feature
 * rather than a finish:
 *
 * - The play control is an icon carrying [PLAY_LABEL]/[PAUSE_LABEL] as its `contentDescription`
 *   (see `PlayerScreen`'s header for why that is the same accessible name and not a weaker one).
 * - The bar draws a **hairline of progress along its bottom edge**. That line is the only place in
 *   the app that answers "how far into this am I" without opening anything, and it costs two
 *   pixels. It is drawn by [ProgressRule] rather than by `LinearProgressIndicator` for a semantics
 *   reason rather than a visual one: this bar's own `contentDescription` is the handle every
 *   journey uses to find it, and a describable child inside it would make
 *   `onNodeWithContentDescription` ambiguous. See that function.
 * - It **arrives and leaves**, rather than appearing between two frames. See [MiniPlayer]'s body.
 *
 * Same stateful/stateless split as `PlayerScreen`, and for the same reason: the stateless overload
 * is what `MiniPlayerTest` composes on a device without a media session.
 */
@Composable
fun MiniPlayer(
  onOpenPlayer: () -> Unit,
  modifier: Modifier = Modifier,
  viewModel: PlayerViewModel = hiltViewModel(),
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  MiniPlayer(
    uiState = uiState,
    onOpenPlayer = onOpenPlayer,
    onPlayPause = viewModel::playPause,
    onNext = viewModel::next,
    onSkipBack = viewModel::skipBack,
    modifier = modifier,
  )
}

@Composable
internal fun MiniPlayer(
  uiState: PlayerUiState,
  onOpenPlayer: () -> Unit,
  onPlayPause: () -> Unit,
  onNext: () -> Unit,
  onSkipBack: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val content = uiState as? PlayerUiState.Content

  // The bar has to keep drawing the track it is carrying *while it leaves*, and by the time it is
  // leaving the state that named that track is already `NothingPlaying`. Holding the last content
  // is what makes the exit a transition rather than a disappearance. `visible` still follows the
  // live state, so this never shows a bar for a track that has stopped -- only for one frame's
  // worth of animation on its way out. `MiniPlayerTest.theBarLeavesWhenPlaybackStops` pins that.
  var lastContent by remember { mutableStateOf<PlayerUiState.Content?>(null) }
  if (content != null) {
    lastContent = content
  }

  AnimatedVisibility(
    visible = content != null,
    modifier = modifier,
    // **Height, not position.** This composable is a `Scaffold`'s `bottomBar`, so growing the bar's
    // own height is what moves the list above it out of the way; a slide would draw the bar over
    // content whose padding had already jumped. In at [ENTER_MILLIS], out slightly faster -- a
    // control that is arriving deserves to be noticed and one that is leaving does not.
    //
    // Before this the bar was swapped in and out between two frames, which on a browse screen
    // reads as the list flinching.
    enter = if (animationsEnabled()) {
      fadeIn(tween(ENTER_MILLIS)) + expandVertically(tween(ENTER_MILLIS))
    } else {
      EnterTransition.None
    },
    exit = if (animationsEnabled()) {
      fadeOut(tween(EXIT_MILLIS)) + shrinkVertically(tween(EXIT_MILLIS))
    } else {
      ExitTransition.None
    },
  ) {
    val shown = content ?: lastContent
    if (shown != null) {
      MiniPlayerBar(
        content = shown,
        onOpenPlayer = onOpenPlayer,
        onPlayPause = onPlayPause,
        onNext = onNext,
        onSkipBack = onSkipBack,
      )
    }
  }
}

/**
 * Whether this device wants motion at all.
 *
 * "Remove animations" in Android's accessibility settings — and the developer-options animator
 * scale beside it — set `ANIMATOR_DURATION_SCALE` to `0`, and a user who has turned that on has
 * asked for it, often because motion makes them ill. Read once and remembered: it is a global
 * setting that changes about once in an install's life, and re-reading `Settings.Global` on every
 * recomposition of a bar that recomposes once a second would be a content-resolver call per frame.
 */
@Composable
private fun animationsEnabled(): Boolean {
  val resolver = LocalContext.current.contentResolver
  return remember(resolver) {
    Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
  }
}

/** The bar itself, once there is something to put on it. */
@Composable
private fun MiniPlayerBar(
  content: PlayerUiState.Content,
  onOpenPlayer: () -> Unit,
  onPlayPause: () -> Unit,
  onNext: () -> Unit,
  onSkipBack: () -> Unit,
) {
  val (primary, secondary) = miniPlayerLines(content.playback)
  val spoken = miniPlayerSpeech(content.playback)

  Surface(
    modifier = Modifier.fillMaxWidth(),
    // No `tonalElevation`: M3 applies a tonal overlay only when the colour is `surface`, so
    // passing both an explicit `surfaceContainer` and an elevation drew exactly the container
    // colour and the elevation did nothing. The tier itself is what lifts the bar off the page.
    color = MaterialTheme.colorScheme.surfaceContainer,
  ) {
    Column {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
          .fillMaxWidth()
          // The whole bar opens the player, which is what a user reaches for; the button inside it
          // keeps its own click, so tapping play does not also navigate.
          .clickable(onClick = onOpenPlayer)
          .semantics {
            contentDescription = MINI_PLAYER_LABEL
            // **`stateDescription`, and this is an accessibility bug fix rather than a nicety.**
            // A `contentDescription` on a *merging* node replaces the text of everything beneath
            // it for a screen reader, so this bar announced "Now playing, button" and a blind user
            // could not find out what was playing without opening the full player. TalkBack reads
            // the name and then the state, so this adds the track instead of competing with it --
            // and it leaves [MINI_PLAYER_LABEL], which every journey in `:app` finds this bar by
            // and which `PlaybackJourneyTest.notTheMiniPlayer` filters on, byte-for-byte
            // unchanged. Unset rather than blank when the session has named neither field, because
            // an empty state description is a pause TalkBack reads out as nothing at all.
            if (spoken != null) {
              stateDescription = spoken
            }
          }
          // **4dp above and below, 8dp either side, and the asymmetry is the whole change.**
          // The bar's height is `2 * verticalPadding + 48dp` -- the artwork and the play button
          // are both exactly one minimum touch target -- so the vertical pad is the only number
          // here that costs screen. At `sm` it made the bar 64dp; at `xs` it is 56dp, and nothing
          // inside it shrinks: the artwork is still 48dp, the button is still
          // [NitrosonicSpacing.minTouchTarget], and the row itself is still comfortably above the
          // 48dp a thumb needs. `MiniPlayerTest.theBarIsExactlyFiftySixDpTall` holds it there.
          //
          // Horizontal stays at `sm`, because that pad is beside the artwork rather than under it
          // and buys nothing back.
          .padding(horizontal = NitrosonicSpacing.sm, vertical = NitrosonicSpacing.xs),
      ) {
        Artwork(
          uri = content.playback.artworkUri,
          cacheKey = content.playback.mediaId,
          // Null: the bar as a whole is already labelled, and a second description here would read
          // the same element out twice.
          contentDescription = null,
          shape = MaterialTheme.shapes.small,
          modifier = Modifier.size(THUMBNAIL_DP.dp),
        )
        Column(
          modifier = Modifier
            .weight(1f)
            .padding(horizontal = NitrosonicSpacing.md),
        ) {
          Text(
            text = primary,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          // **The failure takes the artist's line**, rather than being added below it. The bar is
          // 64dp and its height is what pushes the browse list up, so a third line would move the
          // whole library whenever a track failed. The artist is the least load-bearing of the two
          // strings, and "Couldn't reach your server." is what the user needs from a bar that has
          // stopped making sound.
          //
          // `error`, and this is the one place in the app where that role is right: it is not a
          // count, not a state, not a warning about a choice -- something the user asked for did
          // not happen. See `LibraryScreen`'s own note for the three cases that are none of those.
          val failure = content.playback.failure
          if (failure == null) {
            Text(
              text = secondary,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          } else {
            Text(
              text = failure.message(),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.error,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
        // Before play, which stays in the corner where the thumb finds it.
        if (content.playback.isAudiobook) {
          SkipBackButton(seconds = content.skipBackSeconds, onClick = onSkipBack)
        } else {
          IconButton(
            onClick = onNext,
            enabled = content.playback.hasNext,
            modifier = Modifier.size(NitrosonicSpacing.minTouchTarget),
          ) {
            Icon(
              imageVector = NitrosonicIcons.SkipNext,
              contentDescription = NEXT_LABEL,
              modifier = Modifier.size(GLYPH_DP.dp),
            )
          }
        }
        // On a failed player this button **retries** -- `PlayerViewModel.playPause` re-prepares
        // rather than calling `play()` into a `STATE_IDLE` player that ignores it -- so its
        // accessible name says "Try again" and not "Play". A screen reader user who is told "Play"
        // and hears nothing has been lied to twice.
        FilledTonalIconButton(
          onClick = onPlayPause,
          modifier = Modifier.size(NitrosonicSpacing.minTouchTarget),
          colors = if (content.playback.isAudiobook) {
            IconButtonDefaults.filledTonalIconButtonColors(
              containerColor = MaterialTheme.colorScheme.tertiaryContainer,
              contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            )
          } else {
            IconButtonDefaults.filledTonalIconButtonColors()
          },
        ) {
          Icon(
            imageVector = if (content.playback.isPlaying) NitrosonicIcons.Pause else NitrosonicIcons.Play,
            contentDescription = when {
              content.playback.failure != null -> RETRY_LABEL
              content.playback.isPlaying -> PAUSE_LABEL
              else -> PLAY_LABEL
            },
            modifier = Modifier.size(GLYPH_DP.dp),
          )
        }
      }
      // A track whose duration is not yet known reads as zero rather than as full: `x / 0` would
      // be a division by zero and `x / 0f` an Infinity, and an Infinity into a width fraction is a
      // bar that claims a track just starting is over.
      // **The bar speaks the voice of what is playing.** `PlaybackState` already carries
      // `isAudiobook`, and this was the one place in the app where "what is playing follows you"
      // was visibly wrong: a teal hairline sat under an amber book shelf, because the rule always
      // drew `primary`. The two players, the bookshelf and the book screens are all `tertiary`
      // for a book; this is the strip that follows the user between them.
      ProgressRule(
        fraction = content.playback.durationMs
          .takeIf { it > 0L }
          ?.let { content.displayPositionMs.toFloat() / it }
          ?: 0f,
        color = if (content.playback.isAudiobook) {
          MaterialTheme.colorScheme.tertiary
        } else {
          MaterialTheme.colorScheme.primary
        },
      )
    }
  }
}

/** The ring with the seconds in it, as the book's own player has it. */
@Composable
private fun SkipBackButton(seconds: Int, onClick: () -> Unit) {
  IconButton(onClick = onClick, modifier = Modifier.size(NitrosonicSpacing.minTouchTarget)) {
    Box(contentAlignment = Alignment.Center) {
      Icon(
        imageVector = NitrosonicIcons.RotateBack,
        contentDescription = skipBackLabel(seconds),
        modifier = Modifier.size(SKIP_GLYPH_DP.dp),
      )
      Text(
        text = seconds.toString(),
        // Part of the drawing, so not in sp: at font scale 1.6 the number ran into its ring.
        style = MaterialTheme.typography.labelSmall.copy(
          fontSize = with(LocalDensity.current) { SKIP_SECONDS_DP.dp.toSp() },
        ),
        modifier = Modifier.clearAndSetSemantics {},
      )
    }
  }
}

/**
 * What the bar tells a screen reader it is carrying, or `null` when the session has named neither
 * the track nor who made it and nothing went wrong.
 *
 * Spoken only: the visible strings are in their own `Text`s. "by" is for a song; the lines of a
 * book are the book and its part. A failure is said as well as drawn, or the button beside it is a
 * "Try again" for something nobody heard of.
 */
internal fun miniPlayerSpeech(playback: PlaybackState): String? {
  val lines = miniPlayerLines(playback).toList().filter(String::isNotBlank)
    .joinToString(if (playback.isAudiobook) BOOK_SEPARATOR else SONG_SEPARATOR)
  return listOfNotNull(lines.takeIf(String::isNotBlank), playback.failure?.message())
    .takeIf { it.isNotEmpty() }
    ?.joinToString(". ")
}

/**
 * The bar's two lines: the track and its artist for music; for a book, the book and the part
 * playing -- a book's files are called "Part 07" or "Track 12", and the bar used to show only
 * that. A one-file book named like its file shows its author rather than the title twice.
 */
internal fun miniPlayerLines(playback: PlaybackState): Pair<String, String> {
  val title = playback.title.orEmpty()
  val artist = playback.artist.orEmpty()
  val book = playback.albumTitle?.takeIf { playback.isAudiobook && it.isNotBlank() }
    ?: return title to artist
  return book to (if (title.isBlank() || title == book) artist else title)
}

/** The bar's own accessible name, and the handle Task 10's journey taps to open the player. */
internal const val MINI_PLAYER_LABEL = "Now playing"

/** The words the book's own player has on its button. */
internal fun skipBackLabel(seconds: Int): String = "Back $seconds seconds"

/** Reads as "Now playing. Fixture Title by Fixture Artist." */
private const val SONG_SEPARATOR = " by "
private const val BOOK_SEPARATOR = ", "

private const val THUMBNAIL_DP = 48
private const val GLYPH_DP = 22
private const val SKIP_GLYPH_DP = 36
private const val SKIP_SECONDS_DP = 11

/**
 * Material's own "enter the screen" and "exit the screen" durations, named rather than inlined so
 * the pair reads as one decision. Out is shorter than in on purpose: a bar arriving is information
 * and a bar leaving is only tidying up.
 */
private const val ENTER_MILLIS = 220
private const val EXIT_MILLIS = 160
