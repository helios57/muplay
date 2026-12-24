package io.github.helios57.nitrosonic.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.helios57.nitrosonic.designsystem.component.Message
import io.github.helios57.nitrosonic.designsystem.component.ScreenHeader
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.model.Album
import io.github.helios57.nitrosonic.model.Song

/**
 * One artist of one library: everything of theirs to play, the albums they made, and the ones of
 * other people they are on.
 */
@Composable
fun ArtistScreen(
  libraryId: Int,
  artistId: String,
  onBack: () -> Unit,
  onOpenAlbum: (String) -> Unit,
  onOpenBook: (String) -> Unit,
  onOpenPlayer: () -> Unit,
  onAddToPlaylist: (List<Song>) -> Unit,
  modifier: Modifier = Modifier,
  viewModel: ArtistViewModel = hiltViewModel(),
) {
  LaunchedEffect(libraryId, artistId) { viewModel.open(libraryId, artistId) }
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  ArtistContent(
    uiState = uiState,
    coverArtUrl = viewModel::coverArtUrl,
    actions = ArtistActions(
      onBack = onBack,
      onOpenAlbum = onOpenAlbum,
      onOpenBook = onOpenBook,
      onPlay = {
        viewModel.play()
        onOpenPlayer()
      },
      onShuffle = {
        viewModel.shuffle()
        onOpenPlayer()
      },
      onPlayAllNext = viewModel::playAllNext,
      onAddAllToQueue = viewModel::enqueueAll,
      onAddAllToPlaylist = { viewModel.withAllSongs(onAddToPlaylist) },
    ),
    modifier = modifier,
  )
}

/** What can be done on an artist's page. */
internal class ArtistActions(
  val onBack: () -> Unit,
  val onOpenAlbum: (String) -> Unit,
  val onOpenBook: (String) -> Unit,
  val onPlay: () -> Unit,
  val onShuffle: () -> Unit,
  val onPlayAllNext: () -> Unit,
  val onAddAllToQueue: () -> Unit,
  val onAddAllToPlaylist: () -> Unit,
)

/** [ArtistScreen] without its view model. */
@Composable
internal fun ArtistContent(
  uiState: ArtistUiState,
  coverArtUrl: suspend (String, Int) -> String,
  actions: ArtistActions,
  modifier: Modifier = Modifier,
) {
  val content = uiState as? ArtistUiState.Content
  // Books are not queued and not shuffled. See `QueueEditor`.
  val playsAsMusic = content != null && !content.isBooks
  Column(modifier = modifier.fillMaxSize()) {
    ScreenHeader(title = content?.name, onBack = actions.onBack) {
      if (playsAsMusic) {
        AllSongsMenuButton(
          items = allSongsMenu(
            onPlayNext = actions.onPlayAllNext,
            onAddToQueue = actions.onAddAllToQueue,
            onAddToPlaylist = actions.onAddAllToPlaylist,
          ),
        )
      }
    }
    when (uiState) {
      ArtistUiState.Loading -> Message(text = ARTIST_LOADING_LABEL, loading = true)
      ArtistUiState.NotFound -> Message(text = ARTIST_NOT_FOUND_LABEL)
      is ArtistUiState.Content -> LazyColumn(
        contentPadding = PaddingValues(
          start = NitrosonicSpacing.gutter,
          end = NitrosonicSpacing.gutter,
          top = NitrosonicSpacing.sm,
          bottom = NitrosonicSpacing.xxl,
        ),
        verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm),
      ) {
        if (playsAsMusic) item { PlayButtons(onPlay = actions.onPlay, onShuffle = actions.onShuffle) }
        val open = if (uiState.isBooks) actions.onOpenBook else actions.onOpenAlbum
        albums(
          heading = if (uiState.isBooks) ARTIST_BOOKS_HEADING else ARTIST_ALBUMS_HEADING,
          albums = uiState.albums,
          detail = ::albumLabel,
          coverArtUrl = coverArtUrl,
          onOpen = open,
        )
        albums(
          heading = APPEARS_ON_HEADING,
          albums = uiState.appearsOn,
          // Whose album it is, because here it is not this page's artist.
          detail = { joined(it.artistName, it.year?.toString()) },
          coverArtUrl = coverArtUrl,
          onOpen = open,
        )
      }
    }
  }
}

private fun LazyListScope.albums(
  heading: String,
  albums: List<Album>,
  detail: (Album) -> String,
  coverArtUrl: suspend (String, Int) -> String,
  onOpen: (String) -> Unit,
) {
  if (albums.isEmpty()) return
  item(key = heading) { SectionHeader(heading) }
  // An album is on one of the two lists and never on both, so its id is unique here.
  items(albums, key = { "album:" + it.id }) { album ->
    AlbumRow(album, detail(album), coverArtUrl, onClick = { onOpen(album.id) })
  }
}

internal const val ARTIST_LOADING_LABEL = "Loading…"
internal const val ARTIST_NOT_FOUND_LABEL = "This library has nothing by this artist any more."
internal const val ARTIST_ALBUMS_HEADING = "Albums"
internal const val ARTIST_BOOKS_HEADING = "Books"
internal const val APPEARS_ON_HEADING = "Appears on"
