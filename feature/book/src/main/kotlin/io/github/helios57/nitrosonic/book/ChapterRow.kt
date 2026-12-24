package io.github.helios57.nitrosonic.book

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicIcons
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicTimecode
import io.github.helios57.nitrosonic.media.BookChapter

/**
 * One chapter and how long it is, on the book's page and in its player.
 *
 * [isCurrent] is the chapter being heard. Three things say so to the eye -- the bars in front, the
 * weight and the colour -- and `selected` says it to a screen reader.
 */
@Composable
internal fun ChapterRow(chapter: BookChapter, isCurrent: Boolean, onClick: () -> Unit) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      // Outside `clickable`, so that what can be pressed is as tall as the row.
      .heightIn(min = NitrosonicSpacing.minTouchTarget)
      .clickable(onClick = onClick)
      .semantics { if (isCurrent) selected = true }
      .padding(vertical = NitrosonicSpacing.xs),
    horizontalArrangement = Arrangement.spacedBy(NitrosonicSpacing.md),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (isCurrent) {
      Icon(
        NitrosonicIcons.NowPlaying,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.tertiary,
        modifier = Modifier.size(NOW_PLAYING_DP.dp).testTag(CURRENT_CHAPTER_MARK),
      )
    }
    Text(
      text = chapterRowLabel(chapter),
      style = MaterialTheme.typography.bodyMedium,
      fontWeight = if (isCurrent) FontWeight.SemiBold else null,
      color = if (isCurrent) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f),
    )
    Text(
      text = formatClock(chapter.durationMs),
      style = MaterialTheme.typography.labelSmall.merge(NitrosonicTimecode),
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

private const val NOW_PLAYING_DP = 18

/** The bars have no words, so the tests need another way to find them. */
internal const val CURRENT_CHAPTER_MARK = "chapter:current"
