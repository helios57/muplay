package io.github.helios57.muplay.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.helios57.muplay.designsystem.component.ADD_ALL_TO_QUEUE_LABEL
import io.github.helios57.muplay.designsystem.component.AddToQueueButton
import io.github.helios57.muplay.designsystem.component.FastScrollBar
import io.github.helios57.muplay.designsystem.component.Message
import io.github.helios57.muplay.designsystem.component.PLAY_ALL_NEXT_LABEL
import io.github.helios57.muplay.designsystem.component.QUEUE_ALL_MENU_LABEL
import io.github.helios57.muplay.designsystem.component.fastScrollBuckets
import io.github.helios57.muplay.designsystem.component.listIndexOf
import io.github.helios57.muplay.designsystem.theme.MuPlayIcons
import io.github.helios57.muplay.designsystem.theme.MuPlaySpacing
import io.github.helios57.muplay.model.Playlist
import io.github.helios57.muplay.model.Song
import kotlinx.coroutines.launch

/**
 * The user's server-side playlists.
 *
 * Drawn from the copy stored on the phone -- see `PlaylistRepository` -- so it is there at once and
 * without a connection. Each showing asks the server what has changed; when that fails the list
 * stays, under one line that says so.
 */
@Composable
fun PlaylistsScreen(
  onOpenPlaylist: (String) -> Unit,
  modifier: Modifier = Modifier,
  viewModel: PlaylistsViewModel = hiltViewModel(),
) {
  LaunchedEffect(Unit) { viewModel.onShown() }
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  PlaylistsScreen(
    uiState = uiState,
    onOpenPlaylist = onOpenPlaylist,
    onLibrarySelected = viewModel::selectLibrary,
    onRetry = viewModel::refresh,
    modifier = modifier,
  )
}

/** The list for one state, stateless so that a test can compose it. See [LibraryScreen]'s. */
@Composable
internal fun PlaylistsScreen(
  uiState: PlaylistsUiState,
  onOpenPlaylist: (String) -> Unit,
  onLibrarySelected: (Int) -> Unit,
  onRetry: () -> Unit,
  modifier: Modifier = Modifier,
) {
  when (val state = uiState) {
    PlaylistsUiState.Loading -> Message(text = PLAYLISTS_LOADING_LABEL, loading = true, modifier = modifier)
    is PlaylistsUiState.Failed -> Column(modifier = modifier.padding(MuPlaySpacing.gutter)) {
      NoticeWithRetry(state.failure.describe(PLAYLISTS_UNKNOWN_FAILURE_LABEL), onRetry)
    }
    is PlaylistsUiState.Content -> {
      val listState = rememberLazyListState()
      val scope = rememberCoroutineScope()
      Box(modifier = modifier.fillMaxWidth()) {
        LazyColumn(
          state = listState,
          modifier = Modifier.fillMaxWidth(),
          contentPadding = PaddingValues(MuPlaySpacing.gutter),
          verticalArrangement = Arrangement.spacedBy(MuPlaySpacing.sm),
        ) {
          // Always an item, if an empty one. The list holds on to its first visible key, so a notice
          // that arrived as a new row over somebody at the top would arrive out of sight.
          item(key = "notice") {
            if (state.showingKeptOnly) NoticeWithRetry(KEPT_ONLY_NOTICE, onRetry)
            state.outOfDate?.let { NoticeWithRetry(outOfDateNotice(it), onRetry) }
          }
          // Above the list and inside it, so it scrolls away with the rows rather than pinning a
          // filter over a long list -- the same arrangement the albums tab uses, drawn by the same
          // `LibraryChips`. Behind `offersChoice`: one library is not a filter, it is a row of
          // screen spent saying so.
          if (state.filter.offersChoice) {
            item { LibraryChips(state = state.filter, onLibrarySelected = onLibrarySelected) }
          }
          state.emptyReason?.let { reason ->
            item { Message(text = reason.toMessage()) }
          }
          items(state.playlists, key = { "playlist:" + it.id }) { playlist ->
            PlaylistRow(
              playlist = playlist,
              badge = keptBadge(state.kept[playlist.id]),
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
          buckets = remember(state.playlists) { fastScrollBuckets(state.playlists.map { it.name }) },
          itemCount = state.playlists.size,
          onBucketSelected = { bucket ->
            scope.launch {
              listState.scrollToItem(
                listIndexOf(bucket, listState.layoutInfo.totalItemsCount, state.playlists.size),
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
  onOpenPlayer: () -> Unit,
  modifier: Modifier = Modifier,
  viewModel: PlaylistViewModel = hiltViewModel(),
) {
  LaunchedEffect(playlistId) { viewModel.open(playlistId) }
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()

  PlaylistScreen(
    uiState = uiState.onScreenOf(playlistId),
    onSongClick = { index -> viewModel.play(index); onOpenPlayer() },
    // No `onOpenPlayer()`: queueing leaves the user in the playlist they are adding from.
    onSongPlayNext = viewModel::playNext,
    onSongAddToQueue = viewModel::enqueue,
    onShuffle = { viewModel.shuffle(); onOpenPlayer() },
    onPlayAllNext = viewModel::playAllNext,
    onAddAllToQueue = viewModel::enqueueAll,
    onKeepOffline = viewModel::keepOffline,
    onRemoveOffline = viewModel::removeOffline,
    onRetryDownloads = viewModel::retryDownloads,
    onRetry = viewModel::retry,
    modifier = modifier,
  )
}

/** The playlist for one state, stateless so that a test can compose it. See [LibraryScreen]'s. */
@Composable
internal fun PlaylistScreen(
  uiState: PlaylistUiState,
  onSongClick: (Int) -> Unit,
  onSongPlayNext: (Int) -> Unit,
  onSongAddToQueue: (Int) -> Unit,
  onShuffle: () -> Unit,
  onPlayAllNext: () -> Unit,
  onAddAllToQueue: () -> Unit,
  onKeepOffline: () -> Unit,
  onRemoveOffline: () -> Unit,
  onRetryDownloads: () -> Unit,
  onRetry: () -> Unit,
  modifier: Modifier = Modifier,
) {
  when (val state = uiState) {
    PlaylistUiState.Loading -> Message(text = PLAYLISTS_LOADING_LABEL, loading = true, modifier = modifier)
    is PlaylistUiState.Failed -> Column(modifier = modifier.padding(MuPlaySpacing.gutter)) {
      NoticeWithRetry(state.failure.describe(PLAYLIST_UNKNOWN_FAILURE_LABEL), onRetry)
    }
    is PlaylistUiState.Content -> LazyColumn(
      modifier = modifier.fillMaxWidth(),
      contentPadding = PaddingValues(MuPlaySpacing.gutter),
      verticalArrangement = Arrangement.spacedBy(MuPlaySpacing.sm),
    ) {
      // One item, so that a notice arriving over somebody at the top of the list is seen. See the
      // list of playlists.
      item(key = "offline") {
        Column {
          if (state.fromKept) NoticeWithRetry(KEPT_COPY_NOTICE, onRetry)
          state.outOfDate?.let { NoticeWithRetry(outOfDateNotice(it), onRetry) }
          KeepOfflineRow(
            status = state.offline,
            onKeep = onKeepOffline,
            onRemove = onRemoveOffline,
            onRetry = onRetryDownloads,
          )
        }
      }
      if (state.songs.isNotEmpty()) {
        item(key = "actions") {
          // Shuffle takes over playback; the queue control beside it deliberately does not. Both
          // act on the whole playlist, so they belong on one line -- and the gap between them is
          // `sm` rather than nothing because two 48dp-minimum targets touching is the collision
          // `TapTargets`' sweep exists to catch.
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuPlaySpacing.sm),
          ) {
            Button(onClick = onShuffle) {
              Icon(MuPlayIcons.Shuffle, contentDescription = null, modifier = Modifier.size(MuPlaySpacing.xl))
              Text(text = SHUFFLE_FOLDER_LABEL, modifier = Modifier.padding(start = MuPlaySpacing.sm))
            }
            AddToQueueButton(
              onPlayNext = onPlayAllNext,
              onAddToQueue = onAddAllToQueue,
              menuLabel = QUEUE_ALL_MENU_LABEL,
              playNextLabel = PLAY_ALL_NEXT_LABEL,
              addToQueueLabel = ADD_ALL_TO_QUEUE_LABEL,
            )
          }
        }
      } else {
        item { Message(text = EMPTY_PLAYLIST_LABEL) }
      }
      itemsIndexed(state.songs, key = { index, song -> "song:$index:" + song.id }) { index, song ->
        // Keyed on index as well as id, deliberately: a playlist may legitimately hold the same
        // song twice, and a duplicate key crashes `LazyColumn` rather than merely looking wrong.
        PlaylistSongRow(
          song = song,
          onClick = { onSongClick(index) },
          onPlayNext = { onSongPlayNext(index) },
          onAddToQueue = { onSongAddToQueue(index) },
        )
      }
    }
  }
}

/** Why this is not what the server says right now, and the way to ask it again. */
@Composable
private fun NoticeWithRetry(text: String, onRetry: () -> Unit) {
  Column {
    Message(text = text)
    TextButton(onClick = onRetry) { Text(RETRY_LABEL) }
  }
}

@Composable
private fun PlaylistRow(playlist: Playlist, badge: String?, onClick: () -> Unit) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clickable(onClick = onClick)
      .heightIn(min = MuPlaySpacing.minTouchTarget)
      .padding(vertical = MuPlaySpacing.xs),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(MuPlaySpacing.md),
  ) {
    Icon(MuPlayIcons.Playlist, contentDescription = null, modifier = Modifier.size(MuPlaySpacing.xl))
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = playlist.name,
        style = MaterialTheme.typography.bodyLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        text = listOfNotNull(trackCountLabel(playlist.songCount), badge).joinToString(" · "),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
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
    modifier = Modifier.fillMaxWidth().heightIn(min = MuPlaySpacing.minTouchTarget),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(MuPlaySpacing.sm),
  ) {
    Icon(MuPlayIcons.Download, contentDescription = null, modifier = Modifier.size(MuPlaySpacing.xl))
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

@Composable
private fun PlaylistSongRow(
  song: Song,
  onClick: () -> Unit,
  onPlayNext: () -> Unit,
  onAddToQueue: () -> Unit,
) {
  Row(
    modifier = Modifier.fillMaxWidth().heightIn(min = MuPlaySpacing.minTouchTarget),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    // A sibling of the queue button, not its parent -- see `AlbumScreen`'s `TrackRow` for the
    // semantics-merging reason a control nested in a clickable row is unreachable to TalkBack.
    Column(
      modifier = Modifier
        .weight(1f)
        .clickable(onClick = onClick)
        .heightIn(min = MuPlaySpacing.minTouchTarget)
        .padding(vertical = MuPlaySpacing.xs),
      verticalArrangement = Arrangement.Center,
    ) {
      Text(
        text = song.title,
        style = MaterialTheme.typography.bodyLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      song.artistName?.let {
        Text(
          text = it,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
    AddToQueueButton(onPlayNext = onPlayNext, onAddToQueue = onAddToQueue)
  }
}

internal const val PLAYLISTS_LOADING_LABEL = "Loading…"
internal const val NO_PLAYLISTS_LABEL = "No playlists on the server yet."
internal const val NO_PLAYLISTS_IN_LIBRARY_LABEL =
  "None of your playlists are in this library."
internal const val EMPTY_PLAYLIST_LABEL = "This playlist is empty."
internal const val RETRY_LABEL = "Try again"
internal const val PLAYLISTS_UNKNOWN_FAILURE_LABEL = "Could not load your playlists."
internal const val PLAYLIST_UNKNOWN_FAILURE_LABEL = "Could not load this playlist."
