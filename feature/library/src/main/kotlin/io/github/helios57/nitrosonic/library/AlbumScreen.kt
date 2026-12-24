package io.github.helios57.nitrosonic.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.helios57.nitrosonic.designsystem.component.Message
import io.github.helios57.nitrosonic.designsystem.component.ScreenHeader
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.model.Album
import io.github.helios57.nitrosonic.model.Song

/**
 * One album: what it is, the two ways to start it, and its tracks.
 *
 * [albumId] is an ordinary parameter, not read from [AlbumViewModel]'s `SavedStateHandle` --
 * see [AlbumViewModel]'s own doc for why: verified on a real device that Navigation 3 populates
 * no such argument for a `NavKey`'s properties. `AlbumRouteJourneyTest` holds both hops of the id:
 * it opens one album in each library and asserts each screen shows that album's own tracks.
 *
 * @param onOpenArtist the album's artist, by the library the album is in and the artist's id.
 * @param onAddToPlaylist asks which playlist the songs are to go into.
 */
@Composable
fun AlbumScreen(
  albumId: String,
  onBack: () -> Unit,
  onOpenPlayer: () -> Unit,
  onOpenArtist: (Int, String) -> Unit,
  onAddToPlaylist: (List<Song>) -> Unit,
  modifier: Modifier = Modifier,
  viewModel: AlbumViewModel = hiltViewModel(),
  playing: NowPlayingViewModel = hiltViewModel(),
) {
  LaunchedEffect(albumId) { viewModel.load(albumId) }
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val playingSongId by playing.songId.collectAsStateWithLifecycle()
  AlbumContent(
    uiState = uiState,
    playingSongId = playingSongId,
    coverArtUrl = viewModel::coverArtUrl,
    actions = AlbumActions(
      onBack = onBack,
      onOpenArtist = onOpenArtist,
      // Play first, then navigate, for the `stateIn(WhileSubscribed)` reason `LibraryScreen` notes.
      onPlay = { index ->
        viewModel.play(index)
        onOpenPlayer()
      },
      onShuffle = {
        viewModel.shuffle()
        onOpenPlayer()
      },
      // No `onOpenPlayer()` in these, and that is the whole distinction: queueing leaves the user
      // where they are, on the album, adding more.
      onPlayNext = viewModel::playNext,
      onAddToQueue = viewModel::enqueue,
      onPlayAllNext = viewModel::playAllNext,
      onAddAllToQueue = viewModel::enqueueAll,
      onAddToPlaylist = onAddToPlaylist,
    ),
    modifier = modifier,
  )
}

/** What can be done on an album's page. */
internal class AlbumActions(
  val onBack: () -> Unit,
  val onOpenArtist: (Int, String) -> Unit,
  val onPlay: (Int) -> Unit,
  val onShuffle: () -> Unit,
  val onPlayNext: (Int) -> Unit,
  val onAddToQueue: (Int) -> Unit,
  val onPlayAllNext: () -> Unit,
  val onAddAllToQueue: () -> Unit,
  val onAddToPlaylist: (List<Song>) -> Unit,
)

/** [AlbumScreen] without its view model, so each of the three states can be drawn by a test. */
@Composable
internal fun AlbumContent(
  uiState: AlbumUiState,
  playingSongId: String?,
  coverArtUrl: suspend (String, Int) -> String,
  actions: AlbumActions,
  modifier: Modifier = Modifier,
) {
  Column(modifier = modifier.fillMaxSize()) {
    // Above the part that scrolls, so that the way back is there at the end of a long album too.
    ScreenHeader(title = null, onBack = actions.onBack) {
      if (uiState is AlbumUiState.Content) {
        AllSongsMenuButton(
          items = allSongsMenu(
            onPlayNext = actions.onPlayAllNext,
            onAddToQueue = actions.onAddAllToQueue,
            onAddToPlaylist = { actions.onAddToPlaylist(uiState.songs) },
          ),
        )
      }
    }
    when (uiState) {
      AlbumUiState.Loading -> Message(text = ALBUM_LOADING_LABEL, loading = true)
      AlbumUiState.NotFound -> Message(text = NOT_FOUND_LABEL)
      // A scrolling `Column` and deliberately **not** a `LazyColumn`. An album's track list is tens
      // of rows, not thousands, so laziness buys nothing here and costs the one property four
      // `:app` journeys rely on: a `Column` composes every row whether or not it is on screen.
      is AlbumUiState.Content -> Column(
        modifier = Modifier
          .fillMaxWidth()
          .verticalScroll(rememberScrollState())
          .padding(
            start = NitrosonicSpacing.gutter,
            end = NitrosonicSpacing.gutter,
            bottom = NitrosonicSpacing.xxl,
          ),
      ) {
        AlbumHeader(uiState.album, uiState.songs, coverArtUrl, actions)
        AlbumTracks(uiState.album, uiState.songs, playingSongId, actions)
      }
    }
  }
}

/** The cover with the album's name, artist and length beside it, and the two buttons below both. */
@Composable
private fun AlbumHeader(
  album: Album,
  songs: List<Song>,
  coverArtUrl: suspend (String, Int) -> String,
  actions: AlbumActions,
) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(NitrosonicSpacing.lg),
  ) {
    CoverArtImage(
      coverArtId = album.coverArtId,
      sizePx = COVER_DETAIL_PX,
      // Null: the name is text beside it, and a graphic repeating it reads the album out twice.
      contentDescription = null,
      urlProvider = coverArtUrl,
      modifier = Modifier.size(COVER_DETAIL_DP.dp),
    )
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = album.name,
        style = MaterialTheme.typography.titleLarge,
        maxLines = ALBUM_NAME_LINES,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.semantics { heading() },
      )
      album.artistName?.let { name ->
        ArtistLine(name, onClick = album.artistId?.let { id -> { actions.onOpenArtist(album.libraryId, id) } })
      }
      Text(
        text = joined(album.year?.toString(), songsLabel(songs)),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = NitrosonicSpacing.xs),
      )
    }
  }
  if (songs.isNotEmpty()) {
    PlayButtons(
      onPlay = { actions.onPlay(0) },
      onShuffle = actions.onShuffle,
      modifier = Modifier.padding(top = NitrosonicSpacing.lg, bottom = NitrosonicSpacing.sm),
    )
  }
}

/** The artist, in the colour of a link when there is a page to open. */
@Composable
private fun ArtistLine(name: String, onClick: (() -> Unit)?) {
  val colors = MaterialTheme.colorScheme
  Text(
    text = name,
    style = MaterialTheme.typography.bodyLarge,
    color = if (onClick == null) colors.onSurfaceVariant else colors.primary,
    maxLines = 2,
    overflow = TextOverflow.Ellipsis,
    modifier = if (onClick == null) {
      Modifier
    } else {
      Modifier
        .clickable(role = Role.Button, onClickLabel = OPEN_ARTIST_ACTION, onClick = onClick)
        .heightIn(min = NitrosonicSpacing.minTouchTarget)
        .wrapContentHeight(Alignment.CenterVertically)
    },
  )
}

@Composable
private fun AlbumTracks(
  album: Album,
  songs: List<Song>,
  playingSongId: String?,
  actions: AlbumActions,
) {
  val tracks = remember(songs) { albumTracks(songs) }
  tracks.forEach { track ->
    track.disc?.let { SectionHeader(discLabel(it)) }
    SongRow(
      song = track.song,
      detail = trackArtist(track.song, album.artistName),
      playing = track.song.id == playingSongId,
      number = track.number,
      menu = songMenu(
        onPlayNext = { actions.onPlayNext(track.index) },
        onAddToQueue = { actions.onAddToQueue(track.index) },
        onAddToPlaylist = { actions.onAddToPlaylist(listOf(track.song)) },
      ),
      onClick = { actions.onPlay(track.index) },
    )
  }
}

internal const val ALBUM_LOADING_LABEL = "Loading…"

/**
 * Only ever shown after a lookup has actually come back empty -- see [AlbumUiState.NotFound].
 *
 * **Public, where every other label in this module is private, and that is deliberate.**
 * `AlbumRouteJourneyTest` asserts this exact wording is *absent* on a healthy album. This
 * repository's journeys normally retype a label rather than import it, so that changing what the
 * user sees fails a test -- but that mechanism is a **presence** assertion going red when it can no
 * longer find the string. An absence assertion over a retyped copy does the opposite: reword this
 * line and the journey starts passing because nothing renders the old sentence any more.
 *
 * The state is unreachable from `:app`'s tier -- there is no user path to a missing album -- so the
 * journey cannot hold a presence assertion to re-arm the convention. Sharing the constant is what
 * is left, and it is the stronger half of the trade anyway: the journey is then asserting the
 * absence of whatever this screen actually says, not of a sentence it was told about once.
 * `ConventionTest`'s `no test constant is used only to assert something is absent` is the gate.
 */
const val NOT_FOUND_LABEL = "That album is no longer in your library."

private const val OPEN_ARTIST_ACTION = "open the artist"
private const val ALBUM_NAME_LINES = 3
private const val COVER_DETAIL_PX = 512
private const val COVER_DETAIL_DP = 128
