package io.github.helios57.nitrosonic.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.helios57.nitrosonic.designsystem.component.FastScrollBar
import io.github.helios57.nitrosonic.designsystem.component.Message
import io.github.helios57.nitrosonic.designsystem.component.ScreenHeader
import io.github.helios57.nitrosonic.designsystem.component.SongMenuItem
import io.github.helios57.nitrosonic.designsystem.component.fastScrollBuckets
import io.github.helios57.nitrosonic.designsystem.component.listIndexOf
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicIcons
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.PlaylistFolders
import io.github.helios57.nitrosonic.model.Song
import kotlinx.coroutines.launch

/**
 * The user's server-side playlists.
 *
 * Drawn from the copy stored on the phone -- see `PlaylistRepository` -- so it is there at once and
 * without a connection. Each showing asks the server what has changed; when that fails the list
 * stays, under one line that says so.
 *
 * @param folder which folder of them, `""` being the top. See [PlaylistFolders].
 */
@Composable
fun PlaylistsScreen(
  folder: String,
  onOpenFolder: (String) -> Unit,
  onOpenPlaylist: (String) -> Unit,
  onNewPlaylist: () -> Unit,
  modifier: Modifier = Modifier,
  viewModel: PlaylistsViewModel = hiltViewModel(),
) {
  LaunchedEffect(Unit) { viewModel.onShown() }
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  PlaylistsScreen(
    uiState = uiState,
    folder = folder,
    onOpenFolder = onOpenFolder,
    onOpenPlaylist = onOpenPlaylist,
    onNewPlaylist = onNewPlaylist,
    onLibrarySelected = viewModel::selectLibrary,
    onRetry = viewModel::refresh,
    modifier = modifier,
  )
}

/** The list for one state, stateless so that a test can compose it. See [LibraryScreen]'s. */
@Composable
internal fun PlaylistsScreen(
  uiState: PlaylistsUiState,
  folder: String,
  onOpenFolder: (String) -> Unit,
  onOpenPlaylist: (String) -> Unit,
  onNewPlaylist: () -> Unit,
  onLibrarySelected: (Int) -> Unit,
  onRetry: () -> Unit,
  modifier: Modifier = Modifier,
) {
  when (val state = uiState) {
    PlaylistsUiState.Loading -> Message(text = PLAYLISTS_LOADING_LABEL, loading = true, modifier = modifier)
    is PlaylistsUiState.Failed -> Column(modifier = modifier.padding(NitrosonicSpacing.gutter)) {
      NoticeWithRetry(state.failure.describe(PLAYLISTS_UNKNOWN_FAILURE_LABEL), onRetry)
    }
    is PlaylistsUiState.Content -> {
      val listState = rememberLazyListState()
      val scope = rememberCoroutineScope()
      val listing = remember(state.playlists, folder) { PlaylistFolders.listing(state.playlists, folder) }
      // Folders and then playlists, as they are drawn, so that the rail jumps to the right row.
      val labels = remember(listing) { listing.folders.map { it.name } + listing.playlists.map { it.name } }
      Box(modifier = modifier.fillMaxWidth()) {
        LazyColumn(
          state = listState,
          modifier = Modifier.fillMaxWidth(),
          contentPadding = SECTION_PADDING,
          verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm),
        ) {
          // One item for all of it. The list holds on to its first visible key, so a notice that
          // arrived as a new row over somebody at the top would arrive out of sight.
          item(key = "head") {
            Column(verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm)) {
              if (state.showingKeptOnly) NoticeWithRetry(KEPT_ONLY_NOTICE, onRetry)
              state.outOfDate?.let { NoticeWithRetry(outOfDateNotice(it), onRetry) }
              // At the top only, for the reason the library's own folders have them only there.
              if (folder.isEmpty() && state.filter.offersChoice) {
                LibraryChips(state = state.filter, onLibrarySelected = onLibrarySelected)
              }
              NewPlaylistRow(onClick = onNewPlaylist)
            }
          }
          val empty = state.emptyReason?.toMessage() ?: EMPTY_PLAYLIST_FOLDER_LABEL.takeIf { labels.isEmpty() }
          empty?.let { item { Message(text = it) } }
          items(listing.folders, key = { "folder:" + it.path }) { inside ->
            IconRow(
              icon = NitrosonicIcons.Folder,
              title = inside.name,
              detail = playlistCountLabel(inside.playlistCount),
              onClick = { onOpenFolder(inside.path) },
            )
          }
          items(listing.playlists, key = { "playlist:" + it.playlist.id }) { (playlist, name) ->
            IconRow(
              icon = NitrosonicIcons.Playlist,
              title = name,
              detail = joined(
                trackCountLabel(playlist.songCount),
                totalLengthLabel(playlist.durationSeconds),
                keptBadge(state.kept[playlist.id]),
              ),
              onClick = { onOpenPlaylist(playlist.id) },
            )
          }
        }
        // Whether this bar appears is the server's decision, not this screen's: playlist order is
        // whatever `getPlaylists` returned, and `offersFastScroll` shows the bar only over a list
        // that really is alphabetical. A user with a hundred playlists on a Navidrome that sorts
        // them by name gets an index; one whose server sorts by changed-date is not offered a
        // control that would jump somewhere arbitrary.
        FastScrollBar(
          buckets = remember(labels) { fastScrollBuckets(labels) },
          itemCount = labels.size,
          onBucketSelected = { bucket ->
            scope.launch {
              listState.scrollToItem(
                listIndexOf(bucket, listState.layoutInfo.totalItemsCount, labels.size),
              )
            }
          },
          modifier = Modifier.align(Alignment.CenterEnd),
        )
      }
    }
  }
}

/** One playlist's songs, in the order the playlist puts them in. */
@Composable
fun PlaylistScreen(
  playlistId: String,
  onBack: () -> Unit,
  onOpenPlayer: () -> Unit,
  onAddToPlaylist: (List<Song>) -> Unit,
  editor: PlaylistEditViewModel,
  modifier: Modifier = Modifier,
  viewModel: PlaylistViewModel = hiltViewModel(),
  playing: NowPlayingViewModel = hiltViewModel(),
) {
  LaunchedEffect(playlistId) { viewModel.open(playlistId) }
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val playingSongId by playing.songId.collectAsStateWithLifecycle()

  PlaylistScreen(
    uiState = uiState.onScreenOf(playlistId),
    playingSongId = playingSongId,
    actions = PlaylistActions(
      onBack = onBack,
      onPlay = { viewModel.play(0); onOpenPlayer() },
      onShuffle = { viewModel.shuffle(); onOpenPlayer() },
      onPlayAllNext = viewModel::playAllNext,
      onAddAllToQueue = viewModel::enqueueAll,
      onAddAllToPlaylist = onAddToPlaylist,
      onRename = editor::askOtherName,
      onDelete = editor::askDelete,
      onRemoveSong = editor::removeSong,
      onKeepOffline = viewModel::keepOffline,
      onRemoveOffline = viewModel::removeOffline,
      onRetryDownloads = viewModel::retryDownloads,
      onRetry = viewModel::retry,
      songs = SongActions(
        onClick = { index -> viewModel.play(index); onOpenPlayer() },
        // No `onOpenPlayer()`: queueing leaves the user in the playlist they are adding from.
        onPlayNext = viewModel::playNext,
        onAddToQueue = viewModel::enqueue,
        onAddToPlaylist = { onAddToPlaylist(listOf(it)) },
      ),
    ),
    modifier = modifier,
  )
}

/** What can be done on a playlist's page. */
internal class PlaylistActions(
  val onBack: () -> Unit,
  val onPlay: () -> Unit,
  val onShuffle: () -> Unit,
  val onPlayAllNext: () -> Unit,
  val onAddAllToQueue: () -> Unit,
  val onAddAllToPlaylist: (List<Song>) -> Unit,
  val onRename: (Playlist) -> Unit,
  val onDelete: (Playlist) -> Unit,
  val onRemoveSong: (Playlist, Int, Song) -> Unit,
  val onKeepOffline: () -> Unit,
  val onRemoveOffline: () -> Unit,
  val onRetryDownloads: () -> Unit,
  val onRetry: () -> Unit,
  val songs: SongActions,
)

/** The playlist for one state, stateless so that a test can compose it. See [LibraryScreen]'s. */
@Composable
internal fun PlaylistScreen(
  uiState: PlaylistUiState,
  playingSongId: String?,
  actions: PlaylistActions,
  modifier: Modifier = Modifier,
) {
  val content = uiState as? PlaylistUiState.Content
  Column(modifier = modifier.fillMaxSize()) {
    ScreenHeader(title = content?.playlist?.name, onBack = actions.onBack) {
      val menu = content?.menu(actions).orEmpty()
      if (menu.isNotEmpty()) AllSongsMenuButton(items = menu)
    }
    when (uiState) {
      PlaylistUiState.Loading -> Message(text = PLAYLISTS_LOADING_LABEL, loading = true)
      is PlaylistUiState.Failed -> Column(modifier = Modifier.padding(NitrosonicSpacing.gutter)) {
        NoticeWithRetry(uiState.failure.describe(PLAYLIST_UNKNOWN_FAILURE_LABEL), actions.onRetry)
      }
      is PlaylistUiState.Content -> LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = SECTION_PADDING,
        verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm),
      ) {
        // One item, so that a notice arriving over somebody at the top of the list is seen. See the
        // list of playlists.
        item(key = "offline") {
          Column {
            if (uiState.songs.isNotEmpty()) {
              Text(
                text = songsLabel(uiState.songs),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            if (uiState.fromKept) NoticeWithRetry(KEPT_COPY_NOTICE, actions.onRetry)
            uiState.outOfDate?.let { NoticeWithRetry(outOfDateNotice(it), actions.onRetry) }
            // Keeping none of no songs would say "On this phone" about nothing.
            if (uiState.songs.isNotEmpty() || uiState.offline != OfflineStatus.NotKept) {
              KeepOfflineRow(
                status = uiState.offline,
                onKeep = actions.onKeepOffline,
                onRemove = actions.onRemoveOffline,
                onRetry = actions.onRetryDownloads,
              )
            }
          }
        }
        if (uiState.songs.isEmpty()) {
          item { Message(text = if (uiState.canEdit) EMPTY_PLAYLIST_LABEL else EMPTY_FOREIGN_PLAYLIST_LABEL) }
        } else {
          item(key = "actions") { PlayButtons(onPlay = actions.onPlay, onShuffle = actions.onShuffle) }
        }
        // Keyed on the place as well as the id: a playlist may hold the same song twice, and a
        // duplicate key crashes `LazyColumn`.
        itemsIndexed(uiState.songs, key = { index, song -> "song:$index:" + song.id }) { index, song ->
          val remove = SongMenuItem(REMOVE_FROM_PLAYLIST_LABEL) {
            actions.onRemoveSong(uiState.playlist, index, song)
          }
          SongRow(
            song = song,
            detail = song.artistName,
            playing = song.id == playingSongId,
            menu = actions.songs.menu(index, song) + listOfNotNull(remove.takeIf { uiState.canEdit }),
            onClick = { actions.songs.onClick(index) },
          )
        }
      }
    }
  }
}

/** The whole playlist's menu: its songs, if it has any, and the playlist itself if it is theirs. */
private fun PlaylistUiState.Content.menu(actions: PlaylistActions): List<SongMenuItem> {
  val songsMenu = if (songs.isEmpty()) {
    emptyList()
  } else {
    allSongsMenu(actions.onPlayAllNext, actions.onAddAllToQueue) { actions.onAddAllToPlaylist(songs) }
  }
  val playlistMenu = if (canEdit) {
    listOf(
      SongMenuItem(RENAME_PLAYLIST_LABEL) { actions.onRename(playlist) },
      SongMenuItem(DELETE_PLAYLIST_LABEL) { actions.onDelete(playlist) },
    )
  } else {
    emptyList()
  }
  return songsMenu + playlistMenu
}

/** Why this is not what the server says right now, and the way to ask it again. */
@Composable
private fun NoticeWithRetry(text: String, onRetry: () -> Unit) {
  Column {
    Message(text = text)
    TextButton(onClick = onRetry) { Text(RETRY_LABEL) }
  }
}

/**
 * Keep-on-this-phone, as one row: a switch-like button while nothing is kept, the progress while it
 * downloads, and the way back out once it is there. Removing is always offered, so a download the
 * listener changed their mind about can be stopped half-way.
 */
@Composable
private fun KeepOfflineRow(
  status: OfflineStatus,
  onKeep: () -> Unit,
  onRemove: () -> Unit,
  onRetry: () -> Unit,
) {
  Row(
    modifier = Modifier.fillMaxWidth().heightIn(min = NitrosonicSpacing.minTouchTarget),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm),
  ) {
    Icon(NitrosonicIcons.Download, contentDescription = null, modifier = Modifier.size(NitrosonicSpacing.xl))
    when (status) {
      OfflineStatus.NotKept -> TextButton(onClick = onKeep) { Text(KEEP_OFFLINE_LABEL) }
      else -> {
        Text(
          text = status.label().orEmpty(),
          style = MaterialTheme.typography.bodyMedium,
          modifier = Modifier.weight(1f),
        )
        if (status.canRetry()) TextButton(onClick = onRetry) { Text(RETRY_LABEL) }
        TextButton(onClick = onRemove) { Text(REMOVE_OFFLINE_LABEL) }
      }
    }
  }
}

internal const val PLAYLISTS_LOADING_LABEL = "Loading…"
internal const val NO_PLAYLISTS_LABEL =
  "No playlists yet. Make one here, or from the menu beside any song."
internal const val NO_PLAYLISTS_IN_LIBRARY_LABEL =
  "None of your playlists are in this library."
internal const val EMPTY_PLAYLIST_FOLDER_LABEL = "There is nothing in this folder any more."
internal fun playlistCountLabel(count: Int): String = if (count == 1) "1 playlist" else "$count playlists"
internal const val EMPTY_PLAYLIST_LABEL =
  "This playlist is empty. Add songs to it from the menu beside a song or an album."
internal const val EMPTY_FOREIGN_PLAYLIST_LABEL = "This playlist is empty."
internal const val RETRY_LABEL = "Try again"
internal const val PLAYLISTS_UNKNOWN_FAILURE_LABEL = "Could not load your playlists."
internal const val PLAYLIST_UNKNOWN_FAILURE_LABEL = "Could not load this playlist."
