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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.helios57.nitrosonic.designsystem.component.ADD_TO_PLAYLIST_LABEL
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicIcons
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.PlaylistFolders

/**
 * Whatever [PlaylistEditViewModel] is asking at the moment, over whatever screen is up. Nothing at
 * all while it asks nothing.
 */
@Composable
fun PlaylistEditDialogs(viewModel: PlaylistEditViewModel) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  when (val question = uiState.question) {
    null -> Unit
    is PlaylistQuestion.Which -> {
      val playlists by viewModel.playlists.collectAsStateWithLifecycle(initialValue = emptyList())
      WhichPlaylistSheet(
        adding = songsBeingAdded(question.songs),
        playlists = playlists,
        uiState = uiState,
        onChosen = viewModel::addTo,
        onNew = { folder -> viewModel.askNewName(question.songs, folder) },
        onDismiss = viewModel::dismiss,
      )
    }
    is PlaylistQuestion.NewName -> NameDialog(
      title = NEW_PLAYLIST_LABEL,
      name = if (question.folder.isEmpty()) "" else question.folder + PlaylistFolders.SEPARATOR,
      confirm = CREATE_LABEL,
      uiState = uiState,
      onConfirm = viewModel::create,
      onDismiss = viewModel::dismiss,
    )
    is PlaylistQuestion.OtherName -> NameDialog(
      title = RENAME_PLAYLIST_LABEL,
      name = question.playlist.name,
      confirm = SAVE_NAME_LABEL,
      uiState = uiState,
      onConfirm = viewModel::rename,
      onDismiss = viewModel::dismiss,
    )
    is PlaylistQuestion.Delete -> DeleteDialog(
      playlist = question.playlist,
      uiState = uiState,
      onConfirm = viewModel::delete,
      onDismiss = viewModel::dismiss,
    )
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WhichPlaylistSheet(
  adding: String,
  playlists: List<Playlist>,
  uiState: PlaylistEditUiState,
  onChosen: (Playlist) -> Unit,
  onNew: (folder: String) -> Unit,
  onDismiss: () -> Unit,
) {
  ModalBottomSheet(onDismissRequest = onDismiss) {
    WhichPlaylist(adding, playlists, uiState, onChosen, onNew)
  }
}

/**
 * What the sheet holds, by itself so that a test can draw it.
 *
 * It opens folders in place, like the Playlists tab: forty episodes of one series are one row. A new
 * playlist is made in the folder that is open.
 */
@Composable
internal fun WhichPlaylist(
  adding: String,
  playlists: List<Playlist>,
  uiState: PlaylistEditUiState,
  onChosen: (Playlist) -> Unit,
  onNew: (folder: String) -> Unit,
  modifier: Modifier = Modifier,
) {
  var folder by rememberSaveable { mutableStateOf("") }
  val listing = remember(playlists, folder) { PlaylistFolders.listing(playlists, folder) }
  // Its own for each folder, so that one opens at its top.
  val listState = key(folder) { rememberLazyListState() }
  Column(modifier = modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(horizontal = NitrosonicSpacing.xl)) {
      Text(
        text = ADD_TO_PLAYLIST_LABEL,
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.semantics { heading() },
      )
      Text(
        text = adding,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      SavingOrFailed(uiState)
    }
    LazyColumn(
      state = listState,
      contentPadding = PaddingValues(horizontal = NitrosonicSpacing.xl, vertical = NitrosonicSpacing.md),
    ) {
      if (folder.isNotEmpty()) {
        item(key = "up") {
          IconRow(
            icon = NitrosonicIcons.ArrowBack,
            title = folder,
            detail = LEAVE_PLAYLIST_FOLDER_LABEL,
            onClick = { folder = folder.substringBeforeLast(PlaylistFolders.SEPARATOR, "") },
          )
        }
      }
      item(key = "new") { NewPlaylistRow(onClick = { onNew(folder) }) }
      items(listing.folders, key = { "folder:" + it.path }) { inside ->
        IconRow(
          icon = NitrosonicIcons.Folder,
          title = inside.name,
          detail = playlistCountLabel(inside.playlistCount),
          onClick = { folder = inside.path },
        )
      }
      items(listing.playlists, key = { "playlist:" + it.playlist.id }) { (playlist, name) ->
        IconRow(
          icon = NitrosonicIcons.Playlist,
          title = name,
          detail = trackCountLabel(playlist.songCount),
          onClick = { onChosen(playlist) },
        )
      }
    }
  }
}

@Composable
private fun NameDialog(
  title: String,
  name: String,
  confirm: String,
  uiState: PlaylistEditUiState,
  onConfirm: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  // The cursor goes behind what is there: it is the folder, or the name that is being changed.
  var typed by rememberSaveable(stateSaver = TextFieldValue.Saver) {
    mutableStateOf(TextFieldValue(name, selection = TextRange(name.length)))
  }
  // A folder with nothing behind it is not a name yet.
  val canSave = typed.text.isNotBlank() && !typed.text.trim().endsWith(PlaylistFolders.SEPARATOR) && !uiState.saving
  val focus = remember { FocusRequester() }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = {
      Column {
        OutlinedTextField(
          value = typed,
          onValueChange = { typed = it },
          label = { Text(PLAYLIST_NAME_LABEL) },
          supportingText = { Text(PLAYLIST_FOLDER_HINT) },
          singleLine = true,
          keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Sentences,
            imeAction = ImeAction.Done,
          ),
          keyboardActions = KeyboardActions(onDone = { if (canSave) onConfirm(typed.text) }),
          modifier = Modifier.fillMaxWidth().focusRequester(focus),
        )
        SavingOrFailed(uiState)
        // In here, beside the field: outside, this could run before the dialog has drawn it.
        LaunchedEffect(Unit) { focus.requestFocus() }
      }
    },
    confirmButton = {
      TextButton(onClick = { onConfirm(typed.text) }, enabled = canSave) { Text(confirm) }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text(CANCEL_LABEL) } },
  )
}

@Composable
private fun DeleteDialog(
  playlist: Playlist,
  uiState: PlaylistEditUiState,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(deleteQuestion(playlist.name)) },
    text = {
      Column {
        Text(DELETE_PLAYLIST_EXPLANATION)
        SavingOrFailed(uiState)
      }
    },
    confirmButton = {
      TextButton(onClick = onConfirm, enabled = !uiState.saving) {
        Text(DELETE_LABEL, color = MaterialTheme.colorScheme.error)
      }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text(CANCEL_LABEL) } },
  )
}

@Composable
private fun SavingOrFailed(uiState: PlaylistEditUiState) {
  if (uiState.saving) {
    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = NitrosonicSpacing.md))
  }
  uiState.failure?.let {
    Text(
      text = it,
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.error,
      modifier = Modifier.padding(top = NitrosonicSpacing.md),
    )
  }
}

@Composable
internal fun NewPlaylistRow(onClick: () -> Unit) {
  IconRow(icon = NitrosonicIcons.Plus, title = NEW_PLAYLIST_LABEL, detail = null, onClick = onClick)
}

/** A folder, a playlist: an icon, a name over [detail], and all of it opens. */
@Composable
internal fun IconRow(icon: ImageVector, title: String, detail: String?, onClick: () -> Unit) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clickable(onClick = onClick)
      // The row itself is held at 48dp. Two shorter ones in a list each take touches up to that
      // height anyway, and then from each other.
      .heightIn(min = NitrosonicSpacing.minTouchTarget)
      .padding(vertical = NitrosonicSpacing.xs),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(NitrosonicSpacing.md),
  ) {
    Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(NitrosonicSpacing.xl))
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = MaterialTheme.typography.bodyLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (detail != null) {
        Text(
          text = detail,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

internal const val NEW_PLAYLIST_LABEL = "New playlist"
internal const val RENAME_PLAYLIST_LABEL = "Rename playlist"
internal const val DELETE_PLAYLIST_LABEL = "Delete playlist"
internal const val REMOVE_FROM_PLAYLIST_LABEL = "Remove from this playlist"
internal const val PLAYLIST_NAME_LABEL = "Name"
internal const val PLAYLIST_FOLDER_HINT = "For a folder, write it in front: Audio plays/Episode 1"
internal const val LEAVE_PLAYLIST_FOLDER_LABEL = "Leave this folder"
internal const val CREATE_LABEL = "Create"
internal const val SAVE_NAME_LABEL = "Save"
internal const val DELETE_LABEL = "Delete"
internal const val CANCEL_LABEL = "Cancel"
internal const val DELETE_PLAYLIST_EXPLANATION =
  "It is deleted on the server too. The songs in it stay where they are."
internal fun deleteQuestion(playlist: String): String = "Delete $playlist?"
