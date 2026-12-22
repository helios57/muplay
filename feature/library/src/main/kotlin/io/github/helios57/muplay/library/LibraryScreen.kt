package io.github.helios57.muplay.library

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
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.helios57.muplay.designsystem.component.AddToQueueButton
import io.github.helios57.muplay.designsystem.component.FastScrollBar
import io.github.helios57.muplay.designsystem.component.Message
import io.github.helios57.muplay.designsystem.component.fastScrollBuckets
import io.github.helios57.muplay.designsystem.component.listIndexOf
import io.github.helios57.muplay.database.fraction
import io.github.helios57.muplay.designsystem.theme.MuPlayIcons
import io.github.helios57.muplay.designsystem.theme.MuPlaySpacing
import io.github.helios57.muplay.model.Album
import io.github.helios57.muplay.model.Artist
import io.github.helios57.muplay.model.Song
import kotlinx.coroutines.launch

@Composable
fun LibraryScreen(
  onAlbumClick: (String) -> Unit,
  onOpenPlayer: () -> Unit,
  modifier: Modifier = Modifier,
  onBookClick: (String) -> Unit = onAlbumClick,
  viewModel: LibraryViewModel = hiltViewModel(),
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  LibraryScreen(
    uiState = uiState,
    onLibrarySelected = viewModel::selectLibrary,
    onQueryChanged = viewModel::search,
    onShuffle = viewModel::shuffle,
    onRefresh = viewModel::refresh,
    onAlbumClick = { id -> if (uiState.opensAsBook(id)) onBookClick(id) else onAlbumClick(id) },
    // Play first, then navigate. The order is not cosmetic: `playShuffled` reads `uiState.value`,
    // and navigating away first is what would let `stateIn(WhileSubscribed)` drop the state out
    // from under it.
    onShuffledSongClick = { index ->
      viewModel.playShuffled(index)
      onOpenPlayer()
    },
    // No `onOpenPlayer()`: queueing leaves the user in the shuffle they are adding from, which is
    // the distinction the control exists for and the shape the other three track lists already use.
    onShuffledPlayNext = viewModel::playShuffledNext,
    onShuffledAddToQueue = viewModel::enqueueShuffled,
    foundActions = FoundActions(
      onSongClick = { index ->
        val book = uiState.bookOfFoundSong(index)
        if (book != null) {
          onBookClick(book)
        } else {
          viewModel.playFound(index)
          onOpenPlayer()
        }
      },
      onSongPlayNext = viewModel::playFoundNext,
      onSongAddToQueue = viewModel::enqueueFound,
      onArtistClick = viewModel::openArtist,
      onArtistClosed = viewModel::closeArtist,
    ),
    coverArtUrl = viewModel::coverArtUrl,
    modifier = modifier,
  )
}

/** What can be done with a search's songs and artists. Its albums are [LibraryScreen]'s own. */
internal class FoundActions(
  val onSongClick: (Int) -> Unit,
  val onSongPlayNext: (Int) -> Unit,
  val onSongAddToQueue: (Int) -> Unit,
  val onArtistClick: (Artist) -> Unit,
  val onArtistClosed: () -> Unit,
)

/**
 * The browse screen: pick a library, search it, shuffle it, or open an album.
 *
 * It used to be the app's only screen, and carried everything that had nowhere else to go -- a card
 * into the audiobook shelf sitting in the middle of the album list, and a row of text buttons for
 * settings below it. Those are now the navigation bar's Books tab and the top bar's settings
 * control. What is left here is one library and the things you do to it.
 *
 * ### What the design pass changed, and why each change is a defect rather than a preference
 *
 * **An album row is the tap target.** Every row used to be followed by a full-width
 * `Button("Open")` *underneath* it, so a shelf of four albums was four identical filled pills and
 * the row itself did nothing when tapped — which is the first thing anybody tries. The row is now
 * a tonal card with `Modifier.clickable`, and [OPEN_LABEL] survives as a quiet word at its trailing
 * edge in the accent colour. That word is deliberate and not decoration: it is the string five
 * `:app` journeys and the store-screenshot generator find an album row by, and it also tells a
 * first-time user what the row does. Keeping the label while moving the action is what let this
 * change land without editing a single test.
 *
 * **`Books` is a door, painted in the audiobook voice.** It used to be a full-width
 * `OutlinedButton`, which on a phone reads as a disabled section header — a hairline rectangle with
 * a word centred in it. It is now a `tertiaryContainer` card with a line of supporting copy, and
 * `tertiary` is the one colour on this screen that is not `primary`. That is the palette's own
 * semantics doing real work rather than being decorative: `Color.kt` reserves `primary` for music
 * and `tertiary` for audiobooks, so the single control that leaves the music half announces where
 * it goes before it is read.
 *
 * **Everything is on the scale.** `MuPlaySpacing` (including the shared [MuPlaySpacing.gutter]),
 * `MuPlayShapes` and `Type.kt`'s styles, where this file previously wrote `16.dp` and `8.dp` by
 * hand and set no styles at all. Every tappable row is now at least
 * [MuPlaySpacing.minTouchTarget]; a shuffled row was previously a `bodyLarge` line box (24dp) with
 * `8.dp` above and below it, which is 40dp -- under the 48dp both Android's accessibility guidance
 * and Material's own `minimumInteractiveComponentSize` ask for.
 *
 * ### The strings on this screen are a contract, and the layout around them is not
 *
 * `BrowseJourneyTest`, `AlbumRouteJourneyTest`, `ScopedShuffleJourneyTest`, `FirstRunJourneyTest`,
 * `PlaybackJourneyTest`, `TranscodeSeekJourneyTest`, `AudiobookResumeJourneyTest` and
 * `StoreScreenshotsTest` all find nodes here by exact visible text. Two of them go further and read
 * *positions*: `PlaybackJourneyTest.openTheMusicAlbum` pairs an [OPEN_LABEL] node with the album
 * name nearest it vertically, and its `shuffledRows` takes every clickable text node between the
 * [SHUFFLE_HEADING] heading and the topmost [OPEN_LABEL] to be a shuffled row.
 *
 * Both survive this pass because of one property worth stating: **`Modifier.clickable` merges its
 * descendants' semantics** (measured in this repository — see `PlaybackJourneyTest.shuffledRows`'s
 * note about the mini player). So a clickable row is *one* node carrying every string inside it,
 * which means an album row still resolves to exactly one [OPEN_LABEL] node, that node is now
 * centred on the album name rather than a row below it (the pairing distance goes to zero rather
 * than merely staying small), and a shuffled row still answers `SemanticsProperties.Text.first()`
 * with its title because the title is composed first.
 *
 * ### `internal`, not `private`, so this module can compose it on a device
 *
 * The same split, and the same reason, as `:feature:player`'s `QueueScreen`: the stateless overload
 * takes a [LibraryUiState] and eight lambdas, so `LibraryScreenTest` composes it against a state
 * built by hand with no Hilt graph, no mirror and no server. That is not a convenience -- two of
 * the callbacks below and the A-Z rail's jump are **unreachable from `:app`'s journeys against the
 * CI container**, and were measured at 0.00 for three days because of it. The container's music
 * library holds one album, and [FastScrollBar] refuses to draw over fewer than
 * `FAST_SCROLL_MIN_ITEMS` rows -- correctly, so no journey can ever drag a rail that is not there.
 * A hand-built twenty-album shelf can.
 */
@Composable
internal fun LibraryScreen(
  uiState: LibraryUiState,
  onLibrarySelected: (Int) -> Unit,
  onQueryChanged: (String) -> Unit,
  onShuffle: () -> Unit,
  onRefresh: () -> Unit,
  onAlbumClick: (String) -> Unit,
  onShuffledSongClick: (Int) -> Unit,
  onShuffledPlayNext: (Int) -> Unit,
  onShuffledAddToQueue: (Int) -> Unit,
  foundActions: FoundActions,
  coverArtUrl: suspend (String, Int) -> String,
  modifier: Modifier = Modifier,
) {
  // ONE `LazyColumn` for the whole screen, and this is a defect fix rather than a refactor.
  //
  // The header used to be a `Column` -- chips, search, Shuffle, Books, the maintenance row -- with
  // the album `LazyColumn` nested at the bottom, and the shuffled tracks rendered into that outer
  // `Column` with `forEachIndexed`. A shuffle draws up to `DEFAULT_SHUFFLE_SIZE` = 100 rows of
  // ~48dp, so one tap on "Shuffle this library" pushed roughly ninety rows and every album off the
  // bottom of a container that **could not scroll**. The library became unreachable until the user
  // navigated away and back.
  //
  // Nothing saw it. The seeded corpus is four tracks, so a shuffle here draws four rows and fits --
  // which is why no journey and no store screenshot has ever rendered the broken case. It is a
  // defect that only exists on a real library.
  //
  // Everything is an `item` now, so the header scrolls away with the content. That is the second
  // benefit: the primary action used to sit under ~300dp of always-visible furniture, at the far
  // end of a thumb's reach on the one screen used while walking.
  // The rows the A-Z bar indexes, and the only rows it may index: an album shelf is ordered by the
  // mirror's `sortName`, everything above it on this screen is not a shelf, and a search -- whose
  // answer is ordered by how well it matches -- or an empty state replaces the shelf entirely.
  // `emptyReason != null` is precisely "there are no albums drawn", so taking the list from there
  // rather than from `albums` keeps the bar's idea of the list identical to the list.
  val content = uiState as? LibraryUiState.Content
  val shelf = content?.takeIf { it.emptyReason == null && it.found == null }?.albums.orEmpty()
  // Folded up again by the next letter: "all 40 songs" was about the search before it.
  var allSongs by rememberSaveable(content?.query) { mutableStateOf(false) }
  var allArtists by rememberSaveable(content?.query) { mutableStateOf(false) }
  val listState = rememberLazyListState()
  val scope = rememberCoroutineScope()

  // An artist's albums stand in for the results on this very screen, so back has to mean "to the
  // results" there; without this it would leave the library, or the app.
  BackHandler(enabled = content?.found?.artist != null, onBack = foundActions.onArtistClosed)

  Box(modifier = modifier) {
    LazyColumn(
      state = listState,
      modifier = Modifier.padding(
        start = MuPlaySpacing.gutter,
        end = MuPlaySpacing.gutter,
        top = MuPlaySpacing.md,
      ),
      verticalArrangement = Arrangement.spacedBy(MuPlaySpacing.md),
      contentPadding = PaddingValues(bottom = MuPlaySpacing.lg),
    ) {
      when (uiState) {
        LibraryUiState.Loading -> item { Message(text = LIBRARY_LOADING_LABEL, loading = true) }
        LibraryUiState.NoLibraries ->
          // Distinct from "this library is empty": the fix is finishing setup, not syncing.
          item { Message(text = NO_LIBRARIES_LABEL) }
        is LibraryUiState.Content -> {
          // Behind `offersChoice`, so a server with one library does not spend a row on a chip that
          // cannot be unselected. The same row is now drawn by the folders and playlists tabs --
          // `LibraryChips` moved out of this file for that -- and this is the guard all three share.
          val filter = LibraryFilterState(uiState.libraries, uiState.selectedLibraryId)
          if (filter.offersChoice) {
            item { LibraryChips(state = filter, onLibrarySelected = onLibrarySelected) }
          }

          // Keyed, so that the field keeps its focus and the keyboard whatever comes and goes around it.
          item(key = "search") {
            OutlinedTextField(
              value = uiState.query,
              onValueChange = onQueryChanged,
              label = { Text(SEARCH_LABEL) },
              singleLine = true,
              shape = MaterialTheme.shapes.medium,
              modifier = Modifier.fillMaxWidth(),
            )
          }

          // Both of these act on the whole library, and a search is looking for one thing in it: the
          // results belong directly under the box they are being typed into.
          if (uiState.found == null) {
            // The primary action, and the only filled control on the screen: full width so its label
            // sets on one line. It used to be a third of a row, which is what wrapped
            // "Shuffle this library" onto two lines in the published store screenshot.
            item {
              Button(
                onClick = onShuffle,
                shape = MaterialTheme.shapes.medium,
                contentPadding = PaddingValues(vertical = MuPlaySpacing.md),
                modifier = Modifier.fillMaxWidth().heightIn(min = MuPlaySpacing.minTouchTarget),
              ) {
                Text(text = SHUFFLE_LABEL, style = MaterialTheme.typography.titleSmall)
              }
            }

            // Refresh, and only Refresh. The Books card and the Settings button that used to share
            // this space are now the navigation bar's Books tab and the top bar's settings control:
            // neither was a library action, and having them here was most of what made this screen
            // read as a pile rather than as a place. What is left is the one thing a user does *to
            // this library* -- pick up a change made on the server since the app started.
            item {
              Row(horizontalArrangement = Arrangement.spacedBy(MuPlaySpacing.sm)) {
                TextButton(onClick = onRefresh) { Text(REFRESH_LABEL) }
              }
            }
          }

          // `onSurfaceVariant`, not `error`. All four of this string's values are *states* -- checking,
          // the server is mid-scan, the server was unreachable, or nothing to say -- and three of them
          // are ordinary. Painting "the server is scanning" red tells the user something is broken
          // when nothing is.
          uiState.syncMessage?.let {
            item {
              Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }

          if (uiState.found == null && uiState.shuffled.isNotEmpty()) {
            item { SectionHeader(SHUFFLE_HEADING) }
            // `itemsIndexed`, and the index is the row's own position in the very list this screen
            // is rendering -- so "the third row" and "the third song of the shuffle" cannot drift
            // apart. Passing `song.id` and having the view model look it up again would be a second
            // lookup to get wrong.
            //
            // Keyed on the id, and the key is prefixed. A `LazyColumn` key must be unique across the
            // WHOLE list, and this list also renders albums; a bare id would collide the moment a
            // track and an album shared one. That exact collision crashed the requests screen once
            // (`Key "LIDARR:mb-album-1" was already used`), so the prefixes are not decoration.
            itemsIndexed(uiState.shuffled, key = { _, song -> "shuffled:" + song.id }) { index, song ->
              SongRow(
                song = song,
                detail = song.artistName,
                canQueue = uiState.canQueue(song),
                onClick = { onShuffledSongClick(index) },
                onPlayNext = { onShuffledPlayNext(index) },
                onAddToQueue = { onShuffledAddToQueue(index) },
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

          uiState.found?.let { found ->
            foundRows(
              found = found,
              canQueue = uiState::canQueue,
              hasAlbums = uiState.albums.isNotEmpty(),
              allSongs = allSongs,
              onAllSongs = { allSongs = true },
              allArtists = allArtists,
              onAllArtists = { allArtists = true },
              onArtistClick = { artist ->
                foundActions.onArtistClick(artist)
                // Their name and the way back are at the top, and the list would stay where it is.
                scope.launch { listState.scrollToItem(0) }
              },
              actions = foundActions,
            )
          }

          val emptyReason = uiState.emptyReason
          if (emptyReason != null) {
            // Not one sentence for four situations: a search that matched nothing, a sync still
            // running, a sync that failed, and a library that really is empty each say their own
            // thing. See `LibraryEmptyReason`.
            item {
              // The first run is the one empty state that is *going somewhere*, and the only one a
              // user is asked to wait through. It gets a bar; the other three are answers, not waits.
              if (emptyReason is LibraryEmptyReason.Syncing) {
                SyncingMessage(emptyReason)
              } else {
                Text(text = emptyReason.toMessage(), color = MaterialTheme.colorScheme.onSurfaceVariant)
              }
            }
          } else {
            items(uiState.albums, key = { "album:" + it.id }) { album ->
              AlbumRow(album = album, coverArtUrl = coverArtUrl, onClick = { onAlbumClick(album.id) })
            }
          }
        }
      }
    }

    FastScrollBar(
      buckets = remember(shelf) { fastScrollBuckets(shelf.map { it.name }) },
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

/**
 * What a search found besides albums, and the heading over the albums that follow.
 *
 * Songs first: a title is what most searches are for, and until this existed the one thing this
 * box could not find. Songs and artists start folded to [FOUND_ROWS] when something comes after
 * them, so that fifty songs *by* an artist do not hide the artist.
 */
private fun LazyListScope.foundRows(
  found: FoundRows,
  canQueue: (Song) -> Boolean,
  hasAlbums: Boolean,
  allSongs: Boolean,
  onAllSongs: () -> Unit,
  allArtists: Boolean,
  onAllArtists: () -> Unit,
  onArtistClick: (Artist) -> Unit,
  actions: FoundActions,
) {
  if (found.artist != null) {
    item(key = "artist") { OpenedArtist(found.artist.name, onClose = actions.onArtistClosed) }
    return
  }

  if (found.songs.isNotEmpty()) {
    val shown = found.songs.unfolded(allSongs || (found.artists.isEmpty() && !hasAlbums))
    item(key = "songs") { SectionHeader(FOUND_SONGS_HEADING) }
    // The index is into `found.songs`, which `shown` is the head of. See the shuffled rows.
    itemsIndexed(shown, key = { _, song -> "found:" + song.id }) { index, song ->
      SongRow(
        song = song,
        detail = listOfNotNull(song.artistName, song.albumName).joinToString(" · "),
        canQueue = canQueue(song),
        onClick = { actions.onSongClick(index) },
        onPlayNext = { actions.onSongPlayNext(index) },
        onAddToQueue = { actions.onSongAddToQueue(index) },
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

/** Whose albums these are, and the way back to the results. */
@Composable
private fun OpenedArtist(name: String, onClose: () -> Unit) {
  Row(verticalAlignment = Alignment.CenterVertically) {
    IconButton(onClick = onClose) {
      Icon(MuPlayIcons.ArrowBack, contentDescription = BACK_TO_RESULTS_LABEL)
    }
    Text(
      text = name,
      style = MaterialTheme.typography.titleMedium,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.semantics { heading() },
    )
  }
}

@Composable
private fun ArtistRow(artist: Artist, onClick: () -> Unit) {
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .clickable(onClick = onClick)
      .heightIn(min = MuPlaySpacing.minTouchTarget)
      .padding(vertical = MuPlaySpacing.sm),
    verticalArrangement = Arrangement.spacedBy(MuPlaySpacing.xs),
  ) {
    Text(
      text = artist.name,
      style = MaterialTheme.typography.titleSmall,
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

/**
 * An eyebrow over a section: sentence case, `labelMedium`, wide tracking, muted — the same rule
 * `BookshelfScreen` follows, so the two shelves read as one app.
 *
 * `heading()`, so TalkBack's heading navigation can jump the shuffle result rather than swiping
 * through every row above it. **Not** `text.uppercase()`: [SHUFFLE_HEADING] is what
 * `ScopedShuffleJourneyTest` waits to appear and disappear ten times over, and transforming the
 * string would break every finder while a screen reader spelled the result out letter by letter.
 */
@Composable
private fun SectionHeader(text: String) {
  Text(
    text = text,
    style = MaterialTheme.typography.labelMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier
      .padding(top = MuPlaySpacing.sm, bottom = MuPlaySpacing.xs)
      .semantics { heading() },
  )
}

/**
 * One song of the shuffle result, or of a search, with [detail] under its title.
 *
 * [detail] is **one** string even when it names both the artist and the album. As two, a found
 * song's row would be a second node carrying exactly the album's name, beside the album's own.
 *
 * The title is composed **first** on purpose: `Modifier.clickable` merges this row into a single
 * semantics node, and `PlaybackJourneyTest.shuffledRows` reads each row's identity as
 * `SemanticsProperties.Text.first()`. Composing the artist above the title would silently make
 * that journey assert on artist names.
 */
@Composable
private fun SongRow(
  song: Song,
  detail: String?,
  canQueue: Boolean,
  onClick: () -> Unit,
  onPlayNext: () -> Unit,
  onAddToQueue: () -> Unit,
) {
  Row(verticalAlignment = Alignment.CenterVertically) {
    // **The tap target is this column, not the whole row**, and the queue button is its sibling
    // rather than its child. `Modifier.clickable` merges its descendants, so a button nested inside
    // the clickable area would be tappable by a finger and invisible to TalkBack and to every
    // merged-tree matcher -- including `PlaybackJourneyTest.shuffledRows`, which reads each row's
    // identity as `SemanticsProperties.Text.first()` off exactly this node. The same shape
    // `AlbumScreen`'s `TrackRow` and the queue screen's own rows carry.
    Column(
      modifier = Modifier
        .weight(1f)
        .clickable(onClick = onClick)
        .heightIn(min = MuPlaySpacing.minTouchTarget)
        .padding(vertical = MuPlaySpacing.sm),
      verticalArrangement = Arrangement.spacedBy(MuPlaySpacing.xs),
    ) {
      Text(
        text = song.title,
        style = MaterialTheme.typography.titleSmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      detail?.let {
        Text(
          text = it,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
    if (canQueue) AddToQueueButton(onPlayNext = onPlayNext, onAddToQueue = onAddToQueue)
  }
}

/**
 * One album on the shelf: a card, its cover, its name over its artist, and [OPEN_LABEL].
 *
 * The click is on the `Row` inside the `Surface` rather than on the `Surface` itself only because
 * the two are equivalent here and this is the shape `BookshelfScreen` already uses.
 *
 * The cover carries no `contentDescription`: the row renders the album's name as text three
 * millimetres away, and a graphic repeating it would read the album out twice and make an
 * `onNodeWithContentDescription` in a journey ambiguous. `BookshelfScreen` and `MiniPlayer` make
 * the same call for the same reason.
 */
@Composable
private fun AlbumRow(album: Album, coverArtUrl: suspend (String, Int) -> String, onClick: () -> Unit) {
  Surface(
    shape = MaterialTheme.shapes.medium,
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier
        .clickable(onClick = onClick)
        .heightIn(min = MuPlaySpacing.minTouchTarget)
        .padding(MuPlaySpacing.md),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(MuPlaySpacing.md),
    ) {
      CoverArtImage(
        coverArtId = album.coverArtId,
        sizePx = COVER_THUMBNAIL_PX,
        contentDescription = null,
        urlProvider = coverArtUrl,
        modifier = Modifier.size(COVER_THUMBNAIL_DP.dp),
      )
      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(MuPlaySpacing.xs),
      ) {
        Text(
          text = album.name,
          style = MaterialTheme.typography.titleSmall,
          maxLines = ALBUM_TITLE_LINES,
          overflow = TextOverflow.Ellipsis,
        )
        album.artistName?.let {
          Text(
            text = it,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
      // The word, not a button. See this file's own header: the row is the target now, and this
      // is both the affordance that says so and the string every journey finds a row by.
      Text(
        text = OPEN_LABEL,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
      )
    }
  }
}

private const val SEARCH_LABEL = "Search this library"
private const val SHUFFLE_LABEL = "Shuffle this library"

/** `internal`, not `private`: [LibraryViewModel]'s scan-in-progress message names this control, and
 *  a message that names a button by a string typed twice is a message that drifts. */
internal const val REFRESH_LABEL = "Refresh library"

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
    verticalArrangement = Arrangement.spacedBy(MuPlaySpacing.sm),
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

// The Settings button, the Books door and the line of copy under it left this file when the four
// tabs landed: settings is the top bar's control and books is a navigation destination, so neither
// is a string this screen renders any more. Their three KDoc blocks outlived them by one commit,
// two of them documenting whatever declaration happened to follow. Deleted rather than reassigned
// -- a doc comment that survives its subject is worse than none, because it reads as current.

private const val NO_LIBRARIES_LABEL =
  "No libraries yet. Finish setup to choose what each library is for."
private const val SHUFFLE_HEADING = "Shuffled"
internal const val FOUND_SONGS_HEADING = "Songs"
internal const val FOUND_ARTISTS_HEADING = "Artists"
internal const val FOUND_ALBUMS_HEADING = "Albums"
internal const val BACK_TO_RESULTS_LABEL = "Back to the search results"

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
private const val OPEN_LABEL = "Open"
private const val COVER_THUMBNAIL_PX = 128
private const val COVER_THUMBNAIL_DP = 56
private const val ALBUM_TITLE_LINES = 2
