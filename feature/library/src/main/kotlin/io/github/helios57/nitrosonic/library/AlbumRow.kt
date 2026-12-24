package io.github.helios57.nitrosonic.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.model.Album

/**
 * One album on the shelf: a card, its cover, its name over [detail], and [OPEN_LABEL].
 *
 * The whole card is the button. [OPEN_LABEL] is the word that says so, and what the journeys find
 * an album by.
 *
 * The cover carries no `contentDescription`: the album's name is text beside it, and TalkBack would
 * read it twice.
 */
@Composable
internal fun AlbumRow(
  album: Album,
  detail: String?,
  coverArtUrl: suspend (String, Int) -> String,
  onClick: () -> Unit,
) {
  Surface(
    shape = MaterialTheme.shapes.medium,
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier
        .clickable(onClick = onClick)
        .heightIn(min = NitrosonicSpacing.minTouchTarget)
        .padding(NitrosonicSpacing.md),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(NitrosonicSpacing.md),
    ) {
      CoverArtImage(
        coverArtId = album.coverArtId,
        sizePx = COVER_THUMBNAIL_PX,
        contentDescription = null,
        urlProvider = coverArtUrl,
        modifier = Modifier.size(COVER_THUMBNAIL_DP.dp),
      )
      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.xs),
      ) {
        Text(
          text = album.name,
          style = MaterialTheme.typography.titleSmall,
          maxLines = ALBUM_TITLE_LINES,
          overflow = TextOverflow.Ellipsis,
        )
        if (!detail.isNullOrBlank()) {
          Text(
            text = detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
      Text(
        text = OPEN_LABEL,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
      )
    }
  }
}

internal const val OPEN_LABEL = "Open"
private const val COVER_THUMBNAIL_PX = 128
private const val COVER_THUMBNAIL_DP = 56
private const val ALBUM_TITLE_LINES = 2
