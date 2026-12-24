package io.github.helios57.nitrosonic.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import io.github.helios57.nitrosonic.designsystem.component.fastScrollBuckets
import io.github.helios57.nitrosonic.designsystem.component.listIndexOf
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicIcons
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.model.Song
import kotlinx.coroutines.launch

/**
 * Browsing the library by folder, and shuffling a folder with everything under it.
 *
 * One screen per folder, pushed onto the back stack, so the system back gesture is what walks back
 * up the tree -- there is no bespoke "up" control to get out of step with it, and a user who has
 * descended six folders leaves the same way they came.
 *
 * [path] is read off the navigation key at the call site and handed to the ViewModel from a
 * `LaunchedEffect`, exactly as `AlbumScreen` does with `albumId`: Navigation 3 populates no
 * `SavedStateHandle` argument from a key's own properties, and `AlbumViewModel`'s KDoc carries the
 * device crash transcript that established it.
 */
@Composable
fun FolderScreen(
  path: String,
  onOpenFolder: (String) -> Unit,
  onOpenPlayer: () -> Unit,
  onAddToPlaylist: (List<Song>) -> Unit,
  modifier: Modifier = Modifier,
  viewModel: FolderViewModel = hiltViewModel(),
  playing: NowPlayingViewModel = hiltViewModel(),
) {
  LaunchedEffect(path) { viewModel.open(path) }
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val libraryFilter by viewModel.libraryFilter.collectAsStateWithLifecycle()
  val playingSongId by playing.songId.collectAsStateWithLifecycle()

  val state = uiState
  if (state == null) {
    Message(text = FOLDER_LOADING_LABEL, loading = true, modifier = modifier)
    return
  }
  FolderScreen(
    uiState = state,
    libraryFilter = libraryFilter,
    playingSongId = playingSongId,
    actions = FolderActions(
      onLibrarySelected = viewModel::selectLibrary,
      onOpenFolder = onOpenFolder,
      onPlay = { viewModel.playFolder(); onOpenPlayer() },
      onShuffle = { viewModel.shuffleFolder(); onOpenPlayer() },
      onPlayAllNext = viewModel::playAllNext,
      onAddAllToQueue = viewModel::enqueueAll,
      onAddAllToPlaylist = { viewModel.withAllSongs(onAddToPlaylist) },
      tracks = SongActions(
        onClick = { index -> viewModel.playTrack(index); onOpenPlayer() },
        // No `onOpenPlayer()`: queueing leaves the user in the folder they are adding from.
        onPlayNext = viewModel::playNext,
        onAddToQueue = viewModel::enqueue,
        onAddToPlaylist = { onAddToPlaylist(listOf(it)) },
      ),
    ),
    modifier = modifier,
  )
}

/** What can be done with a folder. All of it but [tracks] is about everything beneath it. */
internal class FolderActions(
  val onLibrarySelected: (Int) -> Unit,
  val onOpenFolder: (String) -> Unit,
  val onPlay: () -> Unit,
  val onShuffle: () -> Unit,
  val onPlayAllNext: () -> Unit,
  val onAddAllToQueue: () -> Unit,
  val onAddAllToPlaylist: () -> Unit,
  val tracks: SongActions,
)

/**
 * The stateless overload, `internal` for the reason `LibraryScreen`'s is: `FolderScreenTest`
 * composes it against a listing built by hand, and three of the callbacks below plus the A-Z rail's
 * jump are unreachable from `:app`. The rail needs `FAST_SCROLL_MIN_ITEMS` rows in one folder and
 * the CI container's deepest folder holds two.
 */
@Composable
internal fun FolderScreen(
  uiState: FolderUiState,
  libraryFilter: LibraryFilterState,
  playingSongId: String?,
  actions: FolderActions,
  modifier: Modifier = Modifier,
) {
  // Subfolders and then tracks, as one list, because that is what the `LazyColumn` below draws and
  // an index over half of a list would jump to the wrong half. `FolderPaths` sorts subfolders
  // case-insensitively by name, so a folder that holds only folders -- an `Artists` directory, the
  // usual reason anybody opens this screen -- gets a working A-Z. A folder that also holds tracks
  // usually does not: tracks are ordered by path and labelled by title, and those two disagree the
  // moment a filename starts with a track number. `offersFastScroll` is what decides, per folder,
  // per composition, rather than this screen guessing on behalf of a library it cannot see.
  val labels = uiState.folders.map { it.name } + uiState.tracks.map { it.title }
  val listState = rememberLazyListState()
  val scope = rememberCoroutineScope()

  Box(modifier = modifier.fillMaxWidth()) {
    LazyColumn(
      state = listState,
      modifier = Modifier.fillMaxWidth(),
      contentPadding = SECTION_PADDING,
      verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm),
    ) {
      // **At the root only.** Below it the screen is showing one library's subtree, and a chip row
      // there would offer to swap the tree out from under a path the user walked down -- which
      // `FolderViewModel.selectLibrary` will honour, and which reads as the folder having emptied
      // itself. The tab bar is one tap away and lands here, so nothing is unreachable.
      //
      // `parentPath` rather than `path.isEmpty()`: the same fact, read off the one place that
      // already decides it -- see `folderContent`.
      if (uiState.parentPath == null && libraryFilter.offersChoice) {
        item { LibraryChips(state = libraryFilter, onLibrarySelected = actions.onLibrarySelected) }
      }

      if (uiState.canShuffle) {
        item {
          Row(verticalAlignment = Alignment.CenterVertically) {
            PlayButtons(
              onPlay = actions.onPlay,
              onShuffle = actions.onShuffle,
              modifier = Modifier.weight(1f),
            )
            if (uiState.canQueue) {
              AllSongsMenuButton(
                items = allSongsMenu(
                  onPlayNext = actions.onPlayAllNext,
                  onAddToQueue = actions.onAddAllToQueue,
                  onAddToPlaylist = actions.onAddAllToPlaylist,
                ),
                modifier = Modifier.padding(start = NitrosonicSpacing.sm),
              )
            }
          }
        }
      }

      if (uiState.emptyReason != null) {
        item { Message(text = uiState.emptyReason.toMessage()) }
      }

      items(uiState.folders, key = { "folder:" + it.path }) { folder ->
        IconRow(
          icon = NitrosonicIcons.Folder,
          title = folder.name,
          // Counted through every folder below it, because that is what playing it plays.
          detail = trackCountLabel(folder.trackCount),
          onClick = { actions.onOpenFolder(folder.path) },
        )
      }

      // Indexed so a tap can name its own row, which is what makes the queue start on the song the
      // user pointed at rather than on the first one.
      itemsIndexed(uiState.tracks, key = { _, song -> "track:" + song.id }) { index, song ->
        SongRow(
          song = song,
          detail = song.artistName,
          playing = song.id == playingSongId,
          menu = if (uiState.canQueue) actions.tracks.menu(index, song) else emptyList(),
          onClick = { actions.tracks.onClick(index) },
        )
      }
    }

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

internal const val FOLDER_LOADING_LABEL = "Loading…"
