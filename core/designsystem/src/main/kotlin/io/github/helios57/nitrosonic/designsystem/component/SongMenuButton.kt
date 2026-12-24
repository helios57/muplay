package io.github.helios57.nitrosonic.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicIcons
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing

/** One line of a [SongMenuButton]'s menu. */
class SongMenuItem(val label: String, val onClick: () -> Unit)

/**
 * What can be done with a song, or with a whole list of them, besides playing it.
 *
 * **Here rather than in each screen**, because an album, a folder, a playlist and a search all list
 * songs, and a control repeated four times becomes four controls.
 *
 * **A menu rather than buttons in the row**: a song's row is itself tappable, and small controls
 * packed into it each grow to Material's 48dp minimum and then fight over the same pixels. See
 * `TapTargets`.
 *
 * Nothing in it touches what is playing now; the row's own tap is what does.
 *
 * @param menuLabel the button's accessible name. A list's header and its rows both have this
 *   button, and they must not be called the same.
 */
@Composable
fun SongMenuButton(
  items: List<SongMenuItem>,
  modifier: Modifier = Modifier,
  menuLabel: String = SONG_MENU_LABEL,
) {
  var open by remember { mutableStateOf(false) }
  // The menu hangs on this box, so that it opens at the button and not at the start of the row.
  Box(modifier = modifier) {
    IconButton(onClick = { open = true }) {
      Icon(
        imageVector = NitrosonicIcons.More,
        contentDescription = menuLabel,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(NitrosonicSpacing.xl),
      )
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
      items.forEach { item ->
        DropdownMenuItem(
          text = { Text(item.label) },
          onClick = {
            open = false
            item.onClick()
          },
        )
      }
    }
  }
}

/**
 * The button's accessible name, and the lines of its menu.
 *
 * Public because the feature modules render this control and their journeys find it by these exact
 * strings.
 */
const val SONG_MENU_LABEL: String = "Song options"

const val PLAY_NEXT_LABEL: String = "Play next"

const val ADD_TO_QUEUE_LABEL: String = "Add to queue"

const val ADD_TO_PLAYLIST_LABEL: String = "Add to playlist"

/** The same, for the button in a list's header, which takes the whole list. */
const val ALL_SONGS_MENU_LABEL: String = "Options for all songs"

const val PLAY_ALL_NEXT_LABEL: String = "Play all next"

const val ADD_ALL_TO_QUEUE_LABEL: String = "Add all to queue"

const val ADD_ALL_TO_PLAYLIST_LABEL: String = "Add all to playlist"
