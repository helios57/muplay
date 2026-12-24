package io.github.helios57.nitrosonic.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import io.github.helios57.nitrosonic.designsystem.component.ADD_ALL_TO_PLAYLIST_LABEL
import io.github.helios57.nitrosonic.designsystem.component.ADD_ALL_TO_QUEUE_LABEL
import io.github.helios57.nitrosonic.designsystem.component.ADD_TO_PLAYLIST_LABEL
import io.github.helios57.nitrosonic.designsystem.component.ADD_TO_QUEUE_LABEL
import io.github.helios57.nitrosonic.designsystem.component.ALL_SONGS_MENU_LABEL
import io.github.helios57.nitrosonic.designsystem.component.PLAY_ALL_NEXT_LABEL
import io.github.helios57.nitrosonic.designsystem.component.PLAY_NEXT_LABEL
import io.github.helios57.nitrosonic.designsystem.component.SongMenuButton
import io.github.helios57.nitrosonic.designsystem.component.SongMenuItem
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicIcons
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicTimecode
import io.github.helios57.nitrosonic.model.Song

/** The menu of one song in a list. */
internal fun songMenu(
  onPlayNext: () -> Unit,
  onAddToQueue: () -> Unit,
  onAddToPlaylist: () -> Unit,
): List<SongMenuItem> = listOf(
  SongMenuItem(PLAY_NEXT_LABEL, onPlayNext),
  SongMenuItem(ADD_TO_QUEUE_LABEL, onAddToQueue),
  SongMenuItem(ADD_TO_PLAYLIST_LABEL, onAddToPlaylist),
)

/** The menu of a whole list of songs. */
internal fun allSongsMenu(
  onPlayNext: () -> Unit,
  onAddToQueue: () -> Unit,
  onAddToPlaylist: () -> Unit,
): List<SongMenuItem> = listOf(
  SongMenuItem(PLAY_ALL_NEXT_LABEL, onPlayNext),
  SongMenuItem(ADD_ALL_TO_QUEUE_LABEL, onAddToQueue),
  SongMenuItem(ADD_ALL_TO_PLAYLIST_LABEL, onAddToPlaylist),
)

/** The button of a list's header, which takes the whole list. */
@Composable
internal fun AllSongsMenuButton(items: List<SongMenuItem>, modifier: Modifier = Modifier) {
  SongMenuButton(items = items, menuLabel = ALL_SONGS_MENU_LABEL, modifier = modifier)
}

/**
 * One song in a list: its number on an album, its title over [detail], and its length.
 *
 * **The menu is a sibling of the part that plays, not a child of it.** `Modifier.clickable` merges
 * its descendants into one semantics node, so a button inside it could be tapped by a finger and
 * not be found by TalkBack.
 *
 * @param detail **one** string even when it names both the artist and the album: as two, a row
 *   would carry exactly the album's name, beside the album's own row in the same list.
 * @param number the song's place on its album. A bare number is what an album's row starts with;
 *   every other list's row starts with the title, and the journeys tell the rows apart by that.
 * @param playing this is the song the player has now. The mark takes the number's place, and stands
 *   before the length where there is none: at the start it would push the title aside, and back
 *   again when the next song begins.
 * @param menu empty for a song that can go nowhere, such as a file of a book. See `QueueEditor`.
 */
@Composable
internal fun SongRow(
  song: Song,
  detail: String?,
  playing: Boolean,
  menu: List<SongMenuItem>,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  number: Int? = null,
) {
  Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Row(
      modifier = Modifier
        .weight(1f)
        .clickable(onClick = onClick)
        .heightIn(min = NitrosonicSpacing.minTouchTarget)
        .padding(vertical = NitrosonicSpacing.xs),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(NitrosonicSpacing.md),
    ) {
      if (playing && number != null) {
        PlayingMark()
      } else if (number != null) {
        Text(
          text = number.toString(),
          style = MaterialTheme.typography.bodyMedium.merge(NitrosonicTimecode),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.End,
          modifier = Modifier.widthIn(min = NitrosonicSpacing.xl),
        )
      }
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = song.title,
          style = MaterialTheme.typography.bodyLarge,
          color = if (playing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
          maxLines = SONG_TITLE_LINES,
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
      if (playing && number == null) PlayingMark()
      trackLengthLabel(song.durationSeconds)?.let {
        Text(
          text = it,
          style = MaterialTheme.typography.bodySmall.merge(NitrosonicTimecode),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
    if (menu.isNotEmpty()) SongMenuButton(items = menu)
  }
}

@Composable
private fun PlayingMark() {
  Icon(
    imageVector = NitrosonicIcons.NowPlaying,
    contentDescription = PLAYING_NOW_LABEL,
    tint = MaterialTheme.colorScheme.primary,
    modifier = Modifier.size(NitrosonicSpacing.xl),
  )
}

/** Starts a list of songs, in its order or in none. Both take over what is playing. */
@Composable
internal fun PlayButtons(onPlay: () -> Unit, onShuffle: () -> Unit, modifier: Modifier = Modifier) {
  Row(
    modifier = modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm),
  ) {
    Button(
      onClick = onPlay,
      shape = MaterialTheme.shapes.medium,
      contentPadding = PLAY_BUTTON_PADDING,
      modifier = Modifier.weight(1f).heightIn(min = NitrosonicSpacing.minTouchTarget),
    ) { LabelledIcon(NitrosonicIcons.Play, PLAY_ALL_LABEL) }
    FilledTonalButton(
      onClick = onShuffle,
      shape = MaterialTheme.shapes.medium,
      contentPadding = PLAY_BUTTON_PADDING,
      modifier = Modifier.weight(1f).heightIn(min = NitrosonicSpacing.minTouchTarget),
    ) { LabelledIcon(NitrosonicIcons.Shuffle, SHUFFLE_ALL_LABEL) }
  }
}

@Composable
internal fun LabelledIcon(icon: ImageVector, label: String) {
  Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(NitrosonicSpacing.xl))
  Text(
    text = label,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
    modifier = Modifier.padding(start = NitrosonicSpacing.sm),
  )
}

/** An eyebrow over a section. A heading, so that TalkBack can go from one to the next. */
@Composable
internal fun SectionHeader(text: String, modifier: Modifier = Modifier) {
  Text(
    text = text,
    style = MaterialTheme.typography.labelMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = modifier
      .padding(top = NitrosonicSpacing.sm, bottom = NitrosonicSpacing.xs)
      .semantics { heading() },
  )
}

/** Not the mini player's "Now playing", which the journeys tell that bar by. */
internal const val PLAYING_NOW_LABEL = "Playing now"
internal const val PLAY_ALL_LABEL = "Play"
internal const val SHUFFLE_ALL_LABEL = "Shuffle"

private const val SONG_TITLE_LINES = 2
private val PLAY_BUTTON_PADDING = PaddingValues(horizontal = NitrosonicSpacing.md, vertical = NitrosonicSpacing.sm)
