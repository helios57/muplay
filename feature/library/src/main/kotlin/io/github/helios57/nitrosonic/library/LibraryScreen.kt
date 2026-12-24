package io.github.helios57.nitrosonic.library

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.helios57.nitrosonic.database.AlbumSort
import io.github.helios57.nitrosonic.database.fraction
import io.github.helios57.nitrosonic.designsystem.component.FastScrollBar
import io.github.helios57.nitrosonic.designsystem.component.Message
import io.github.helios57.nitrosonic.designsystem.component.SongMenuItem
import io.github.helios57.nitrosonic.designsystem.component.fastScrollBuckets
import io.github.helios57.nitrosonic.designsystem.component.listIndexOf
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicIcons
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.model.Artist
import io.github.helios57.nitrosonic.model.Song
import kotlinx.coroutines.launch

@Composable
fun LibraryScreen(
  onAlbumClick: (String) -> Unit,
  onOpenPlayer: () -> Unit,
  onOpenArtist: (Int, String) -> Unit,
  onAddToPlaylist: (List<Song>) -> Unit,
  modifier: Modifier = Modifier,
  onBookClick: (String) -> Unit = onAlbumClick,
  viewModel: LibraryViewModel = hiltViewModel(),
  playing: NowPlayingViewModel = hiltViewModel(),
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val playingSongId by playing.songId.collectAsStateWithLifecycle()
  LibraryScreen(
    uiState = uiState,
    playingSongId = playingSongId,
    coverArtUrl = viewModel::coverArtUrl,
    actions = LibraryActions(
      onLibrarySelected = viewModel::selectLibrary,
      onQueryChanged = viewModel::search,
      onShuffle = viewModel::shuffle,
      onRefresh = viewModel::refresh,
      onSort = viewModel::sortBy,
      onAlbumClick = { id -> if (uiState.opensAsBook(id)) onBookClick(id) else onAlbumClick(id) },
      onArtistClick = { artist -> onOpenArtist(artist.libraryId, artist.id) },
      shuffled = SongActions(
        // Play first, then navigate. The order is not cosmetic: `playShuffled` reads
        // `uiState.value`, and navigating away first is what would let `stateIn(WhileSubscribed)`
        // drop the state out from under it.
        onClick = { index ->
          viewModel.playShuffled(index)
          onOpenPlayer()
        },
        // No `onOpenPlayer()`: queueing leaves the user in the list they are adding from.
        onPlayNext = viewModel::playShuffledNext,
        onAddToQueue = viewModel::enqueueShuffled,
        onAddToPlaylist = { onAddToPlaylist(listOf(it)) },
      ),
      found = SongActions(
        onClick = { index ->
          val book = uiState.bookOfFoundSong(index)
          if (book != null) {
            onBookClick(book)
          } else {
            viewModel.playFound(index)
            onOpenPlayer()
          }
        },
        onPlayNext = viewModel::playFoundNext,
        onAddToQueue = viewModel::enqueueFound,
        onAddToPlaylist = { onAddToPlaylist(listOf(it)) },
      ),
    ),
    modifier = modifier,
  )
}

/** What can be done with the songs of one list, each named by its place in it. */
internal class SongActions(
  val onClick: (Int) -> Unit,
  val onPlayNext: (Int) -> Unit,
  val onAddToQueue: (Int) -> Unit,
  val onAddToPlaylist: (Song) -> Unit,
) {
  fun menu(index: Int, song: Song): List<SongMenuItem> = songMenu(
    onPlayNext = { onPlayNext(index) },
    onAddToQueue = { onAddToQueue(index) },
    onAddToPlaylist = { onAddToPlaylist(song) },
  )
}

/** What can be done on this screen. */
internal class LibraryActions(
  val onLibrarySelected: (Int) -> Unit,
  val onQueryChanged: (String) -> Unit,
  val onShuffle: () -> Unit,
  val onRefresh: () -> Unit,
  val onSort: (AlbumSort) -> Unit,
  val onAlbumClick: (String) -> Unit,
  val onArtistClick: (Artist) -> Unit,
  val shuffled: SongActions,
  val found: SongActions,
)

/**
 * The browse screen: pick a library, search it, shuffle it, or open an album.
 *
 * **One `LazyColumn` for the whole screen**, header included. A shuffle draws up to a hundred rows,
 * and in a header that did not scroll they pushed every album off the bottom of the screen.
 *
 * **The strings on this screen are a contract.** The journeys find nodes here by exact text, and
 * two of them read positions: `PlaybackJourneyTest.shuffledRows` takes every clickable text node
 * between the [SHUFFLE_HEADING] heading and the topmost [OPEN_LABEL] to be a shuffled row. That
 * holds because `Modifier.clickable` merges its descendants: a row is one node, whose first text is
 * its title.
 *
 * `internal`, so that this module's tests can draw it from a state built by hand. The seeded
 * library has one album, and the letters down the side need more than that to be drawn at all.
 */
@Composable
internal fun LibraryScreen(
  uiState: LibraryUiState,
  playingSongId: String?,
  coverArtUrl: suspend (String, Int) -> String,
  actions: LibraryActions,
  modifier: Modifier = Modifier,
) {
  // The rows the letters down the side stand for: the shelf, and neither a search's answer, which
  // is ordered by how well it matches, nor an empty screen.
  val content = uiState as? LibraryUiState.Content
  val shelf = content?.takeIf { it.emptyReason == null && it.found == null }?.shelfNames().orEmpty()
  // Folded up again by the next letter: "all 40 songs" was about the search before it.
  var allSongs by rememberSaveable(content?.query) { mutableStateOf(false) }
  var allArtists by rememberSaveable(content?.query) { mutableStateOf(false) }
  val listState = rememberLazyListState()
  val scope = rememberCoroutineScope()

  // Back is out of the search first. It would leave the app otherwise, with the search still there.
  BackHandler(enabled = !content?.query.isNullOrEmpty()) { actions.onQueryChanged("") }

  Box(modifier = modifier) {
    LazyColumn(
      state = listState,
      verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm),
      contentPadding = SECTION_PADDING,
    ) {
      when (uiState) {
        LibraryUiState.Loading -> item { Message(text = LIBRARY_LOADING_LABEL, loading = true) }
        LibraryUiState.NoLibraries ->
          // Distinct from "this library is empty": the fix is finishing setup, not syncing.
          item { Message(text = NO_LIBRARIES_LABEL) }
        is LibraryUiState.Content -> {
          val filter = LibraryFilterState(uiState.libraries, uiState.selectedLibraryId)
          if (filter.offersChoice) {
            item { LibraryChips(state = filter, onLibrarySelected = actions.onLibrarySelected) }
          }

          // Keyed, so that the field keeps its focus and the keyboard whatever comes and goes around it.
          item(key = "search") { SearchField(uiState.query, actions.onQueryChanged) }

          // These act on the whole library, and a search is looking for one thing in it: the
          // results belong directly under the box they are being typed into.
          if (uiState.found == null) item(key = "actions") { LibraryButtons(uiState.sort, actions) }

          // `onSurfaceVariant`, not `error`. All four of this string's values are *states*, and three
          // of them are ordinary. "The server is scanning" in red says something is broken.
          uiState.syncMessage?.let {
            item {
              Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }

          if (uiState.found == null) shuffledRows(uiState, playingSongId, actions.shuffled)

          uiState.found?.let { found ->
            foundRows(
              found = found,
              canQueue = uiState::canQueue,
              playingSongId = playingSongId,
              hasAlbums = uiState.albums.isNotEmpty(),
              allSongs = allSongs,
              onAllSongs = { allSongs = true },
              allArtists = allArtists,
              onAllArtists = { allArtists = true },
              onArtistClick = actions.onArtistClick,
              songs = actions.found,
            )
          }

          val emptyReason = uiState.emptyReason
          if (emptyReason != null) {
            // Not one sentence for four situations. See `LibraryEmptyReason`. The first run is the
            // only one that is *going somewhere*, so it gets a bar.
            item {
              if (emptyReason is LibraryEmptyReason.Syncing) {
                SyncingMessage(emptyReason)
              } else {
                Text(text = emptyReason.toMessage(), color = MaterialTheme.colorScheme.onSurfaceVariant)
              }
            }
          } else {
            items(uiState.albums, key = { "album:" + it.id }) { album ->
              AlbumRow(
                album = album,
                detail = joined(album.artistName, album.year?.toString()),
                coverArtUrl = coverArtUrl,
                onClick = { actions.onAlbumClick(album.id) },
              )
            }
          }
        }
      }
    }

    FastScrollBar(
      buckets = remember(shelf) { fastScrollBuckets(shelf) },
      itemCount = shelf.size,
      onBucketSelected = { bucket ->
        scope.launch {
          listState.scrollToItem(
            listIndexOf(bucket, listState.layoutInfo.totalItemsCount, shelf.size),
          )
        }
      },
      modifier = Modifier.align(Alignment.CenterEnd),
    )
  }
}

@Composable
private fun SearchField(query: String, onQueryChanged: (String) -> Unit) {
  val focus = LocalFocusManager.current
  OutlinedTextField(
    value = query,
    onValueChange = onQueryChanged,
    label = { Text(SEARCH_LABEL) },
    leadingIcon = { Icon(NitrosonicIcons.Search, contentDescription = null, Modifier.size(NitrosonicSpacing.xl)) },
    trailingIcon = if (query.isEmpty()) {
      null
    } else {
      {
        SmallButton(NitrosonicIcons.Close, CLEAR_SEARCH_LABEL, onClick = {
          onQueryChanged("")
          focus.clearFocus()
        })
      }
    },
    singleLine = true,
    shape = MaterialTheme.shapes.medium,
    // The results are there while typing, so all that is left for the key to do is make room.
    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
    modifier = Modifier.fillMaxWidth(),
  )
}

/** What can be done with the whole library. Shuffling it is what the screen is mostly opened for. */
@Composable
private fun LibraryButtons(sort: AlbumSort, actions: LibraryActions) {
  Row(verticalAlignment = Alignment.CenterVertically) {
    Button(
      onClick = actions.onShuffle,
      shape = MaterialTheme.shapes.medium,
      contentPadding = PaddingValues(horizontal = NitrosonicSpacing.md, vertical = NitrosonicSpacing.sm),
      modifier = Modifier.weight(1f).heightIn(min = NitrosonicSpacing.minTouchTarget),
    ) { LabelledIcon(NitrosonicIcons.Shuffle, SHUFFLE_LABEL) }
    SmallButton(
      NitrosonicIcons.Refresh,
      REFRESH_LABEL,
      onClick = actions.onRefresh,
      modifier = Modifier.padding(start = NitrosonicSpacing.sm),
    )
    SortButton(sort, actions.onSort)
  }
}

@Composable
private fun SortButton(sort: AlbumSort, onSort: (AlbumSort) -> Unit) {
  var open by remember { mutableStateOf(false) }
  Box {
    SmallButton(NitrosonicIcons.Sort, sortedByLabel(sort), onClick = { open = true })
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
      AlbumSort.entries.forEach { choice ->
        DropdownMenuItem(
          text = { Text(choice.label()) },
          onClick = {
            open = false
            onSort(choice)
          },
          trailingIcon = if (choice == sort) {
            { Icon(NitrosonicIcons.Check, contentDescription = null, Modifier.size(NitrosonicSpacing.xl)) }
          } else {
            null
          },
          modifier = Modifier.semantics { selected = choice == sort },
        )
      }
    }
  }
}

@Composable
private fun SmallButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
  IconButton(onClick = onClick, modifier = modifier) {
    Icon(imageVector = icon, contentDescription = label, modifier = Modifier.size(NitrosonicSpacing.xl))
  }
}

/**
 * The last shuffle. The index is the row's own position in the list that is rendered, so "the third
 * row" and "the third song of the shuffle" cannot drift apart.
 *
 * Keys carry a prefix here and in [foundRows]: they must be unique across the whole list, which
 * also has albums, and a bare id would collide the moment a song and an album shared one.
 */
private fun LazyListScope.shuffledRows(
  uiState: LibraryUiState.Content,
  playingSongId: String?,
  actions: SongActions,
) {
  if (uiState.shuffled.isEmpty()) return
  item { SectionHeader(SHUFFLE_HEADING) }
  itemsIndexed(uiState.shuffled, key = { _, song -> "shuffled:" + song.id }) { index, song ->
    SongRow(
      song = song,
      detail = song.artistName,
      playing = song.id == playingSongId,
      menu = if (uiState.canQueue(song)) actions.menu(index, song) else emptyList(),
      onClick = { actions.onClick(index) },
    )
  }
  if (uiState.discardedOutOfScope > 0) {
    item {
      Text(
        text = "${uiState.discardedOutOfScope} $OUT_OF_SCOPE_SUFFIX",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

/**
 * What a search found besides albums, and the heading over the albums that follow.
 *
 * Songs first: a title is what most searches are for. Songs and artists start folded to
 * [FOUND_ROWS] when something comes after them, so that fifty songs *by* an artist do not hide the
 * artist.
 */
private fun LazyListScope.foundRows(
  found: FoundRows,
  canQueue: (Song) -> Boolean,
  playingSongId: String?,
  hasAlbums: Boolean,
  allSongs: Boolean,
  onAllSongs: () -> Unit,
  allArtists: Boolean,
  onAllArtists: () -> Unit,
  onArtistClick: (Artist) -> Unit,
  songs: SongActions,
) {
  if (found.songs.isNotEmpty()) {
    val shown = found.songs.unfolded(allSongs || (found.artists.isEmpty() && !hasAlbums))
    item(key = "songs") { SectionHeader(FOUND_SONGS_HEADING) }
    // The index is into `found.songs`, which `shown` is the head of.
    itemsIndexed(shown, key = { _, song -> "found:" + song.id }) { index, song ->
      SongRow(
        song = song,
        detail = joined(song.artistName, song.albumName),
        playing = song.id == playingSongId,
        menu = if (canQueue(song)) songs.menu(index, song) else emptyList(),
        onClick = { songs.onClick(index) },
      )
    }
    val hidden = found.songs.size - shown.size
    if (hidden > 0) {
      item(key = "songs:all") { TextButton(onClick = onAllSongs) { Text(moreSongsLabel(hidden)) } }
    }
  }

  if (found.artists.isNotEmpty()) {
    val shown = found.artists.unfolded(allArtists || !hasAlbums)
    item(key = "artists") { SectionHeader(FOUND_ARTISTS_HEADING) }
    items(shown, key = { "artist:" + it.id }) { artist ->
      ArtistRow(artist = artist, onClick = { onArtistClick(artist) })
    }
    val hidden = found.artists.size - shown.size
    if (hidden > 0) {
      item(key = "artists:all") {
        TextButton(onClick = onAllArtists) { Text(moreArtistsLabel(hidden)) }
      }
    }
  }

  if (hasAlbums) item(key = "albums") { SectionHeader(FOUND_ALBUMS_HEADING) }
}

private fun <T> List<T>.unfolded(all: Boolean): List<T> = if (all) this else take(FOUND_ROWS)

@Composable
private fun ArtistRow(artist: Artist, onClick: () -> Unit) {
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .clickable(onClick = onClick)
      .heightIn(min = NitrosonicSpacing.minTouchTarget)
      .padding(vertical = NitrosonicSpacing.xs),
    verticalArrangement = Arrangement.Center,
  ) {
    Text(
      text = artist.name,
      style = MaterialTheme.typography.bodyLarge,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    Text(
      text = albumCountLabel(artist.albumCount),
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

/** The margins of a section's own list, the same on every tab so that nothing jumps between them. */
internal val SECTION_PADDING = PaddingValues(
  start = NitrosonicSpacing.gutter,
  end = NitrosonicSpacing.gutter,
  top = NitrosonicSpacing.sm,
  bottom = NitrosonicSpacing.lg,
)

internal const val SEARCH_LABEL = "Search this library"
internal const val CLEAR_SEARCH_LABEL = "Clear the search"
internal const val SHUFFLE_LABEL = "Shuffle this library"

/** `internal`, not `private`: the scan-in-progress message names this control. */
internal const val REFRESH_LABEL = "Refresh library"

/** What the sort button is called, which also says what is chosen: the icon alone does not. */
internal fun sortedByLabel(sort: AlbumSort): String = "Sorted by: " + sort.label().lowercase()

/**
 * The first sync, with something that moves.
 *
 * **Why a bar and not just the sentence.** A first sync makes one `getAlbum` round trip per album,
 * so a real library keeps this screen for minutes; it used to be one motionless line of text,
 * which is what a hung app looks like. A user who force-stops it here gets nothing at all, because
 * `SyncEngine` commits its watermark last and a half-finished reconcile is deliberately discarded.
 *
 * **Determinate only when it honestly can be.** `SyncProgress.fraction` is `null` for every state
 * that cannot count itself, and the indeterminate bar is not a lesser fallback there -- it is the
 * true statement: something is happening, and how much is left is not yet known. Substituting a
 * plausible number would make the bar the one thing on this screen that lies, on the screen whose
 * whole design note is that everything it shows must be true at the moment it is shown.
 *
 * Neither the bar nor the text carries a `contentDescription`: the sentence is real text carrying
 * the same counts, so TalkBack reads "37 of 412 albums" rather than "progress bar".
 */
@Composable
private fun SyncingMessage(reason: LibraryEmptyReason.Syncing, modifier: Modifier = Modifier) {
  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm),
  ) {
    Text(text = reason.toMessage(), color = MaterialTheme.colorScheme.onSurfaceVariant)
    val fraction = reason.progress.fraction
    if (fraction == null) {
      LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    } else {
      // The lambda overload, not the deprecated `Float` one.
      LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
    }
  }
}

private const val NO_LIBRARIES_LABEL =
  "No libraries yet. Finish setup to choose what each library is for."
private const val SHUFFLE_HEADING = "Shuffled"
internal const val FOUND_SONGS_HEADING = "Songs"
internal const val FOUND_ARTISTS_HEADING = "Artists"
internal const val FOUND_ALBUMS_HEADING = "Albums"

/** Rows of songs, and of artists, before the rest are folded behind one button. */
internal const val FOUND_ROWS = 5

/**
 * The tail of the line a library-scoped shuffle draws when it had to drop tracks.
 *
 * `public`, for the same reason [NOT_FOUND_LABEL] is: `StoreScreenshotsTest` asserts this sentence
 * is **absent** before it captures `05-shuffle-only-this-library.png`, because a store asset that
 * shows a warning line is not the asset that caption promises. That is an absence assertion over a
 * string the journey cannot make appear -- the seeded library has nothing out of scope -- so a
 * retyped copy would have no presence assertion anywhere to go red when this wording changed, and
 * would simply start passing. See `ConventionTest`'s
 * `no test constant is used only to assert something is absent`.
 *
 * The count is prefixed at the use site, so the rendered line is "$n $OUT_OF_SCOPE_SUFFIX" and a
 * `substring = true` match on this constant finds it.
 */
const val OUT_OF_SCOPE_SUFFIX = "tracks were outside this library and were skipped."
