package io.github.helios57.nitrosonic.book

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicIcons
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.media.SleepTimerController
import io.github.helios57.nitrosonic.model.SkipLengths
import io.github.helios57.nitrosonic.model.SleepTimerState

/**
 * Everything about the book being heard that is a choice, as one wrapping row above the chapters:
 * speed, sleep timer, skip lengths, bookmarks.
 *
 * Each used to have a row of its own, five of them, and the chapters began below the edge of the
 * screen. Each opens its own dialog or menu now. The row wraps and does not scroll sideways: a
 * button behind a swipe nobody knows to make is a button nobody finds.
 *
 * [canChangeSpeed] is false while the book plays on a speaker, none of which takes a speed.
 */
@Composable
internal fun BookTools(
  state: BookPlayerUiState.Content,
  canChangeSpeed: Boolean,
  onSpeed: (Float) -> Unit,
  onSkipSilence: (Boolean) -> Unit,
  onSleepPreset: (Long) -> Unit,
  onEndOfChapter: () -> Unit,
  onCancelTimer: () -> Unit,
  onExtendTimer: () -> Unit,
  onSkipLengths: (SkipLengths) -> Unit,
  onAddBookmark: () -> Unit,
  onToggleBookmarks: () -> Unit,
) {
  FlowRow(
    horizontalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm),
    modifier = Modifier.fillMaxWidth(),
  ) {
    if (canChangeSpeed) {
      SpeedTool(state.speed, state.skipSilence, onSpeed = onSpeed, onSkipSilence = onSkipSilence)
    }
    SleepTool(state.sleepTimer, onPreset = onSleepPreset, onEndOfChapter = onEndOfChapter)
    if (state.sleepTimer is SleepTimerState.Running) {
      // In the row and not in the menu: these are pressed by somebody who heard the voice begin to
      // fade and is not asleep yet.
      Tool(text = EXTEND_TIMER_LABEL, description = EXTEND_TIMER_DESCRIPTION, onClick = onExtendTimer)
      Tool(text = CANCEL_TIMER_TEXT, description = CANCEL_TIMER_LABEL, onClick = onCancelTimer)
    }
    SkipLengthsTool(state.skipLengths, onLengths = onSkipLengths)
    Tool(
      text = ADD_BOOKMARK_TEXT,
      description = ADD_BOOKMARK_LABEL,
      icon = NitrosonicIcons.Bookmark,
      onClick = onAddBookmark,
    )
    if (state.bookmarks.isNotEmpty()) {
      val label = bookmarksButtonLabel(state.bookmarks.size)
      Tool(text = label, description = label, onClick = onToggleBookmarks)
    }
  }
}

/** [text] is short enough to share a line; [description] is the whole name, and what it is found by. */
@Composable
private fun Tool(
  text: String,
  description: String,
  onClick: () -> Unit,
  icon: ImageVector? = null,
  isOn: Boolean = false,
) {
  AssistChip(
    onClick = onClick,
    label = { Text(text) },
    leadingIcon = icon?.let {
      { Icon(it, contentDescription = null, modifier = Modifier.size(TOOL_GLYPH_DP.dp)) }
    },
    colors = if (isOn) {
      AssistChipDefaults.assistChipColors(
        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
        labelColor = MaterialTheme.colorScheme.onTertiaryContainer,
        leadingIconContentColor = MaterialTheme.colorScheme.onTertiaryContainer,
      )
    } else {
      AssistChipDefaults.assistChipColors()
    },
    modifier = Modifier.semantics { contentDescription = description },
  )
}

/** Speed and "skip silence" together: both are about how fast the book goes by. */
@Composable
private fun SpeedTool(
  speed: Float,
  skipSilence: Boolean,
  onSpeed: (Float) -> Unit,
  onSkipSilence: (Boolean) -> Unit,
) {
  var open by rememberSaveable { mutableStateOf(false) }
  Tool(text = speedText(speed), description = formatSpeed(speed), onClick = { open = true })
  if (open) {
    ToolDialog(title = SPEED_LABEL, onClose = { open = false }) {
      SpeedStepper(speed = speed, onSpeed = onSpeed, modifier = Modifier.fillMaxWidth())
      SkipSilenceRow(checked = skipSilence, onCheckedChange = onSkipSilence)
    }
  }
}

/** Open, it lists every time there is. A choice closes it. */
@Composable
private fun SleepTool(timer: SleepTimerState, onPreset: (Long) -> Unit, onEndOfChapter: () -> Unit) {
  var open by rememberSaveable { mutableStateOf(false) }
  Box {
    Tool(
      text = sleepTimerText(timer),
      description = sleepTimerDescription(timer),
      icon = NitrosonicIcons.Moon,
      isOn = timer is SleepTimerState.Running,
      onClick = { open = true },
    )
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
      // The controller owns what a preset is; a second list here would drift from it.
      SleepTimerController.PRESETS.forEach { preset ->
        DropdownMenuItem(
          text = { Text("${preset / 60_000} min") },
          onClick = {
            onPreset(preset)
            open = false
          },
        )
      }
      DropdownMenuItem(
        text = { Text(END_OF_CHAPTER_LABEL) },
        onClick = {
          onEndOfChapter()
          open = false
        },
      )
    }
  }
}

/** Stays open after a choice, unlike the timer's menu: there are two of these to set. */
@Composable
private fun SkipLengthsTool(lengths: SkipLengths, onLengths: (SkipLengths) -> Unit) {
  var open by rememberSaveable { mutableStateOf(false) }
  Tool(
    text = SKIP_LENGTHS_TEXT,
    description = SKIP_LENGTHS_LABEL,
    icon = NitrosonicIcons.RotateForward,
    onClick = { open = true },
  )
  if (open) {
    ToolDialog(title = SKIP_LENGTHS_LABEL, onClose = { open = false }) {
      SkipChoices(SKIP_BACK_HEADING, lengths.backSeconds) {
        onLengths(lengths.copy(backSeconds = it))
      }
      SkipChoices(SKIP_FORWARD_HEADING, lengths.forwardSeconds) {
        onLengths(lengths.copy(forwardSeconds = it))
      }
    }
  }
}

@Composable
private fun SkipChoices(heading: String, chosen: Int, onChoose: (Int) -> Unit) {
  Text(
    text = heading,
    style = MaterialTheme.typography.labelMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
  FlowRow(
    horizontalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm),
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

/** Every choice in it takes effect at once, so there is nothing to cancel and one way out. */
@Composable
private fun ToolDialog(title: String, onClose: () -> Unit, content: @Composable () -> Unit) {
  AlertDialog(
    onDismissRequest = onClose,
    title = { Text(title) },
    text = {
      Column(
        verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm),
        // A phone held sideways is shorter than this.
        modifier = Modifier.verticalScroll(rememberScrollState()),
      ) { content() }
    },
    confirmButton = { TextButton(onClick = onClose) { Text(DONE_LABEL) } },
  )
}

private const val TOOL_GLYPH_DP = 18
