package io.github.helios57.nitrosonic.book

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicIcons
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicTimecode
import io.github.helios57.nitrosonic.model.Bookmark

/**
 * One row per bookmark. The book screen and the player draw the same rows from here, inside the
 * list they already have.
 */
internal fun LazyListScope.bookmarkItems(
  rows: List<BookmarkRow>,
  onOpen: (Bookmark) -> Unit,
  onDelete: (Bookmark) -> Unit,
) {
  // The prefix keeps an id apart from a chapter's index, which is a key in the same list.
  items(rows, key = { "bookmark-${it.bookmark.id}" }) { row ->
    BookmarkListRow(
      row = row,
      onOpen = { onOpen(row.bookmark) },
      onDelete = { onDelete(row.bookmark) },
    )
  }
}

/**
 * In the list and not over it: this app has no snackbar, and one that disappears by itself is no
 * use to somebody who hears the screen instead of seeing it. It stays until it is used or the
 * listener moves to another book.
 */
@Composable
internal fun BookmarkUndoRow(onUndo: () -> Unit) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier.fillMaxWidth().heightIn(min = NitrosonicSpacing.minTouchTarget),
  ) {
    Text(
      text = BOOKMARK_DELETED_LABEL,
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
    )
    TextButton(onClick = onUndo) { Text(UNDO_LABEL) }
  }
}

@Composable
private fun BookmarkListRow(row: BookmarkRow, onOpen: () -> Unit, onDelete: () -> Unit) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      verticalArrangement = Arrangement.Center,
      modifier = Modifier
        .weight(1f)
        .heightIn(min = NitrosonicSpacing.minTouchTarget)
        // Off, not hidden: the file is gone from the server and the note may still matter.
        .clickable(enabled = row.isInBook, onClick = onOpen)
        .padding(vertical = NitrosonicSpacing.xs),
    ) {
      Text(
        text = row.title,
        style = MaterialTheme.typography.bodyMedium,
        color = if (row.isInBook) {
          MaterialTheme.colorScheme.onSurface
        } else {
          MaterialTheme.colorScheme.onSurfaceVariant
        },
        maxLines = NOTE_LINES,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        text = row.place,
        style = MaterialTheme.typography.labelSmall.merge(NitrosonicTimecode),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    IconButton(onClick = onDelete) {
      Icon(NitrosonicIcons.Close, contentDescription = deleteBookmarkLabel(row))
    }
  }
}

/**
 * The note, for a place that is already marked. [place] says which one, because the book went on
 * talking while this was opening.
 */
@Composable
internal fun BookmarkDialog(place: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
  var note by rememberSaveable { mutableStateOf("") }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(ADD_BOOKMARK_LABEL) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.md)) {
        Text(place)
        OutlinedTextField(
          value = note,
          onValueChange = { note = it },
          label = { Text(BOOKMARK_NOTE_LABEL) },
          singleLine = true,
          keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Sentences,
            imeAction = ImeAction.Done,
          ),
          keyboardActions = KeyboardActions(onDone = { onSave(note) }),
          modifier = Modifier.fillMaxWidth(),
        )
      }
    },
    confirmButton = { TextButton(onClick = { onSave(note) }) { Text(SAVE_BOOKMARK_LABEL) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text(CANCEL_LABEL) } },
  )
}

private const val NOTE_LINES = 2
