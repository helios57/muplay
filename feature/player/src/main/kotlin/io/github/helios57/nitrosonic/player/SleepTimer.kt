package io.github.helios57.nitrosonic.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicIcons
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.media.PlaybackState
import io.github.helios57.nitrosonic.media.QueueSnapshot
import io.github.helios57.nitrosonic.media.SleepTimerController
import io.github.helios57.nitrosonic.model.SleepTimerRequest
import io.github.helios57.nitrosonic.model.SleepTimerState
import io.github.helios57.nitrosonic.model.StopMark
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/**
 * The sleep timer, as this screen needs it: the one the audiobook player sets too, so a timer set
 * for a book is still there when music takes over. A seam for the reason [Ratings] is one.
 *
 * Every member is for the main thread; see `SleepTimerController`.
 */
interface SleepTimer {

  val state: StateFlow<SleepTimerState>

  fun start(request: SleepTimerRequest)

  /** Five more minutes. */
  fun extend()

  fun cancel()

  class Impl @Inject constructor(private val controller: SleepTimerController) : SleepTimer {
    override val state: StateFlow<SleepTimerState> = controller.state
    override fun start(request: SleepTimerRequest) = controller.start(request)
    override fun extend() = controller.extend()
    override fun cancel() = controller.cancel()
  }
}

/** One line of the sleep timer's menu. */
internal sealed interface SleepTimerChoice {
  val label: String

  data object More : SleepTimerChoice {
    override val label = "5 more minutes"
  }

  data object Off : SleepTimerChoice {
    override val label = "Turn off"
  }

  data class After(val millis: Long) : SleepTimerChoice {
    override val label get() = "${millis / MINUTE_MS} minutes"
  }

  data object EndOfSong : SleepTimerChoice {
    override val label = "End of this song"
  }
}

/** The menu, from the top. While a timer runs, what can be done with that one comes first. */
internal fun sleepTimerChoices(state: SleepTimerState, canStopWithTheSong: Boolean): List<SleepTimerChoice> =
  buildList {
    if (state is SleepTimerState.Running) {
      add(SleepTimerChoice.More)
      add(SleepTimerChoice.Off)
    }
    SleepTimerController.PRESETS.mapTo(this, SleepTimerChoice::After)
    if (canStopWithTheSong) add(SleepTimerChoice.EndOfSong)
  }

/** What stands under the moon: "42 min", and "42 s" at the very end. */
internal fun sleepTimerLeft(state: SleepTimerState): String? = when {
  state !is SleepTimerState.Running -> null
  state.remainingMs < MINUTE_MS -> "${roundedUp(state.remainingMs, SECOND_MS)} s"
  else -> "${roundedUp(state.remainingMs, MINUTE_MS)} min"
}

/** The same for a screen reader, which reads it out again every time it changes. */
internal fun sleepTimerSpeech(state: SleepTimerState): String? = when {
  state !is SleepTimerState.Running -> null
  state.remainingMs < MINUTE_MS -> "less than a minute left"
  else -> "${sleepTimerLeft(state)} left"
}

private fun roundedUp(millis: Long, unit: Long): Long = (millis + unit - 1) / unit

/**
 * "End of this song", or `null` while its length is not known.
 *
 * The ends of the other songs in [queue] go along: a skip then moves the timer to the end of the song
 * that was skipped to. See [SleepTimerRequest.UntilPosition].
 */
internal fun endOfSong(playback: PlaybackState, queue: QueueSnapshot): SleepTimerRequest.UntilPosition? {
  val mediaId = playback.mediaId?.takeIf { playback.durationMs > 0L } ?: return null
  val here = StopMark(mediaId, playback.durationMs - BEFORE_THE_END_MS)
  val others = queue.items.filter { it.durationMs > 0L && it.mediaId != mediaId }
    .map { StopMark(it.mediaId, it.durationMs - BEFORE_THE_END_MS) }
  return SleepTimerRequest.UntilPosition(mediaId, here.positionMs, listOf(here) + others)
}

/**
 * The moon, and under it what is left while a timer runs.
 *
 * Not an `IconButton`: that is a square of a fixed size, and the time under the icon is not.
 */
@Composable
internal fun SleepTimerButton(
  state: SleepTimerState,
  canStopWithTheSong: Boolean,
  onChoose: (SleepTimerChoice) -> Unit,
  modifier: Modifier = Modifier,
) {
  var open by remember { mutableStateOf(false) }
  val left = sleepTimerLeft(state)
  val spoken = sleepTimerSpeech(state)
  val color =
    if (left == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
  Box(modifier = modifier) {
    Column(
      modifier = Modifier
        .clip(MaterialTheme.shapes.medium)
        .clickable(role = Role.Button) { open = true }
        .semantics { if (spoken != null) stateDescription = spoken }
        .widthIn(min = NitrosonicSpacing.minTouchTarget)
        .heightIn(min = NitrosonicSpacing.minTouchTarget)
        .padding(top = ICON_INSET),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Icon(
        imageVector = NitrosonicIcons.Moon,
        contentDescription = SLEEP_TIMER_LABEL,
        tint = color,
        modifier = Modifier.size(SLEEP_GLYPH),
      )
      if (left != null) {
        Text(
          text = left,
          style = MaterialTheme.typography.labelSmall,
          color = color,
          modifier = Modifier
            .padding(horizontal = NitrosonicSpacing.xs)
            .padding(bottom = NitrosonicSpacing.xs)
            // Said by the button's state.
            .semantics { hideFromAccessibility() },
        )
      }
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
      sleepTimerChoices(state, canStopWithTheSong).forEach { choice ->
        DropdownMenuItem(
          text = { Text(choice.label) },
          onClick = {
            open = false
            onChoose(choice)
          },
        )
        if (choice == SleepTimerChoice.Off) HorizontalDivider()
      }
    }
  }
}

internal const val SLEEP_TIMER_LABEL = "Sleep timer"

/** The timer looks four times a second, and must not see the song at its beginning again instead. */
private const val BEFORE_THE_END_MS = 2 * SleepTimerController.TICK_MS

private const val SECOND_MS = 1_000L
private const val MINUTE_MS = 60_000L

/** The size of its neighbours, and what puts it at their height. */
private val SLEEP_GLYPH = SECONDARY_GLYPH_DP.dp
private val ICON_INSET = (NitrosonicSpacing.minTouchTarget - SLEEP_GLYPH) / 2
