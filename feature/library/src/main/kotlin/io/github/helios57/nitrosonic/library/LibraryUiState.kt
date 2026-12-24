package io.github.helios57.nitrosonic.library

import io.github.helios57.nitrosonic.database.AlbumSort
import io.github.helios57.nitrosonic.model.Album
import io.github.helios57.nitrosonic.model.Artist
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.MusicLibrary
import io.github.helios57.nitrosonic.model.SearchResults
import io.github.helios57.nitrosonic.model.ShuffleResult
import io.github.helios57.nitrosonic.model.Song

/**
 * What the browse screen shows. A sealed interface so the screen's `when` is exhaustive.
 */
sealed interface LibraryUiState {

  /** The mirror has not been read yet. */
  data object Loading : LibraryUiState

  /**
   * There are no libraries at all — setup has not been completed, or the server reports none.
   * A distinct state from an empty [Content], because "finish setup" and "this library is empty"
   * are different problems with different fixes.
   */
  data object NoLibraries : LibraryUiState

  /**
   * @property selectedLibraryId always names a library present in [libraries] — see
   *   [libraryContent], which repairs a stale selection rather than rendering an empty screen.
   * @property albums the whole selected library, or the albums a search found. One list, so the
   *   screen has no branch of its own to get wrong.
   * @property sort what the whole library is listed by. A search has an order of its own.
   * @property found what a search found besides [albums], or `null` when the whole library is
   *   shown -- which includes the moment between typing the first letter and its answer, so that
   *   the shelf is replaced by the results and not by a blank.
   * @property discardedOutOfScope how many songs the last shuffle dropped because the mirror did
   *   not place them in the selected library. Normally zero.
   * @property syncMessage what the last [LibraryViewModel.refresh] found, or `null` when there is
   *   nothing to say. **Every value of it must be true at the moment it is shown**, which is not a
   *   platitude: this string used to read *"your library will update shortly"* while no code
   *   anywhere re-checked, so a user who first opened the app during a server scan was stranded
   *   with a partial library until they force-stopped it. Nothing here may promise a future the
   *   app does not bring about; where an outcome depends on the user, the message names the
   *   control that produces it. It is rendered from [LibraryNotice], not built by hand, and the
   *   second half of that rule is why [LibraryNotice.toMessage] is told whether a mirror exists:
   *   the old wording offered *"your last synced library"* on a first run that had none.
   * @property emptyReason why there is nothing to list, or `null` when there is. Four different
   *   situations used to render one `"Nothing here yet."` — see [LibraryEmptyReason].
   */
  data class Content(
    val libraries: List<MusicLibrary>,
    val selectedLibraryId: Int,
    val query: String,
    val albums: List<Album>,
    val sort: AlbumSort,
    val found: FoundRows?,
    val shuffled: List<Song>,
    val discardedOutOfScope: Int,
    val syncMessage: String?,
    val emptyReason: LibraryEmptyReason?,
  ) : LibraryUiState
}

/** The rows of a search other than its albums. */
data class FoundRows(val songs: List<Song>, val artists: List<Artist>)

/** The last search that was answered: what for, and what came back. */
data class SearchAnswer(val query: String, val results: SearchResults)

/**
 * Whether tapping [albumId] should open the book screen rather than the album screen: true for an
 * album that lives in a library marked as audiobooks. A book's id is its album's id, so the same
 * id opens either.
 */
fun LibraryUiState.opensAsBook(albumId: String): Boolean {
  val content = this as? LibraryUiState.Content ?: return false
  val libraryId = content.albums.firstOrNull { it.id == albumId }?.libraryId ?: return false
  return content.isBooks(libraryId)
}

/**
 * The book to open for the found song at [index], or `null` when it is a song to play.
 *
 * A file of an audiobook is found like any other title, and playing the *search result* from it
 * would run through chapters in the order they matched. The book's own screen has them in order,
 * and knows where the listener stopped.
 */
fun LibraryUiState.bookOfFoundSong(index: Int): String? {
  val content = this as? LibraryUiState.Content ?: return null
  val song = content.found?.songs.orEmpty().getOrNull(index) ?: return null
  return song.albumId.takeIf { content.isBooks(song.libraryId) }
}

/** Not a file of a book: see `QueueEditor`, which would refuse it. */
internal fun LibraryUiState.Content.canQueue(song: Song): Boolean = !isBooks(song.libraryId)

private fun LibraryUiState.Content.isBooks(libraryId: Int): Boolean =
  libraries.firstOrNull { it.id == libraryId }?.role == LibraryRole.AUDIOBOOKS

/**
 * Every rule the browse screen follows, as one pure function.
 *
 * Deliberately not a method on the ViewModel: this is where the branching lives, and a plain
 * function is testable on the JVM in Tier 1, where a ViewModel wired to Room and a server would
 * not be. The ViewModel's own job is reduced to combining flows and calling this.
 */
internal fun libraryContent(
  libraries: List<MusicLibrary>,
  selectedLibraryId: Int?,
  query: String,
  albums: List<Album>,
  sort: AlbumSort,
  search: SearchAnswer?,
  shuffle: ShuffleResult?,
  notice: LibraryNotice,
): LibraryUiState {
  if (libraries.isEmpty()) return LibraryUiState.NoLibraries

  // A selection can go stale between syncs -- a library removed on the server leaves the screen
  // pointed at an id nothing matches, which would render as a permanently empty list.
  val selected = libraries.firstOrNull { it.id == selectedLibraryId }?.id ?: libraries.first().id
  val answer = search?.takeIf { query.isNotBlank() }
  val shown = if (answer == null) albums else answer.results.albums

  // `albums`, not `shown`: whether a *mirror* exists is a question about what was synced, and a
  // search that matches nothing must not be allowed to answer "there is no library behind this".
  val hasMirror = albums.isNotEmpty()

  return LibraryUiState.Content(
    libraries = libraries,
    selectedLibraryId = selected,
    query = query,
    albums = shown,
    sort = sort,
    found = answer?.let { FoundRows(it.results.songs, it.results.artists) },
    shuffled = shuffle?.songs.orEmpty(),
    discardedOutOfScope = shuffle?.discardedOutOfScope ?: 0,
    syncMessage = notice.toMessage(hasMirror),
    emptyReason = emptyReasonFor(shown, answer, notice),
  )
}

/**
 * Which of the four empties this is, or `null` when there is something to list.
 *
 * The order is the whole content of the decision. A search that matched nothing is a search
 * result whatever the sync did, so it comes first; and [LibraryEmptyReason.Empty] — the only
 * member that asserts the library really is empty — is reachable only once every reason to doubt
 * it has been ruled out. The search is named by [SearchAnswer.query] and not by what is in the
 * search box, which may already be a letter ahead of the answer.
 */
private fun emptyReasonFor(
  shown: List<Album>,
  answer: SearchAnswer?,
  notice: LibraryNotice,
): LibraryEmptyReason? = when {
  shown.isNotEmpty() -> null
  answer != null ->
    if (answer.results.isEmpty) LibraryEmptyReason.SearchNoMatch(answer.query) else null
  notice is LibraryNotice.Syncing -> LibraryEmptyReason.Syncing(notice.progress)
  notice is LibraryNotice.Failed -> LibraryEmptyReason.SyncFailed(notice.failure)
  else -> LibraryEmptyReason.Empty
}

/**
 * The names the letters down the side of the list stand for: what it is sorted by. By date there
 * are none, even over a few albums that happen to be in alphabetical order.
 */
internal fun LibraryUiState.Content.shelfNames(): List<String> = when (sort) {
  AlbumSort.NAME -> albums.map { it.name }
  AlbumSort.ARTIST -> albums.map { it.artistName.orEmpty() }
  AlbumSort.RECENTLY_ADDED, AlbumSort.RECENTLY_PLAYED -> emptyList()
}

/** What the menu calls an order, and what the button that opens it says is chosen. */
internal fun AlbumSort.label(): String = when (this) {
  AlbumSort.NAME -> "Album name"
  AlbumSort.ARTIST -> "Artist"
  AlbumSort.RECENTLY_ADDED -> "Recently added"
  AlbumSort.RECENTLY_PLAYED -> "Recently played"
}

/** "1 album", "12 albums". */
internal fun albumCountLabel(count: Int): String = if (count == 1) "1 album" else "$count albums"

/** Says how many are hidden and not how many there are: the search itself stops at fifty. */
internal fun moreSongsLabel(hidden: Int): String =
  if (hidden == 1) "Show 1 more song" else "Show $hidden more songs"

internal fun moreArtistsLabel(hidden: Int): String =
  if (hidden == 1) "Show 1 more artist" else "Show $hidden more artists"
