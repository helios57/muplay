package io.github.helios57.nitrosonic.database

import io.github.helios57.nitrosonic.database.dao.BrowseDao
import io.github.helios57.nitrosonic.model.Album
import io.github.helios57.nitrosonic.model.Artist
import io.github.helios57.nitrosonic.model.SearchResults
import io.github.helios57.nitrosonic.model.Song
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * The browse surface, read entirely from the local mirror.
 *
 * Reading locally rather than per-screen from the server is what makes browsing work offline and
 * instantly, and it is why `SyncEngine` exists. [search] is a mirror search for the same reason:
 * `search3` is implemented and contract-tested on the client, but a complete mirror can answer
 * the same question with no network and no scoping risk.
 */
@Singleton
class BrowseRepository @Inject constructor(
  private val browseDao: BrowseDao,
  private val sourceProvider: SubsonicSourceProvider,
) {

  fun artists(libraryId: Int): Flow<List<Artist>> =
    browseDao.observeArtists(libraryId).map { rows -> rows.map(MirrorMapper::artist) }.flowOn(Dispatchers.Default)

  fun albums(libraryId: Int, sort: AlbumSort = AlbumSort.NAME): Flow<List<Album>> {
    val byName = browseDao.observeAlbums(libraryId).map { rows -> rows.map(MirrorMapper::album) }
    // Observed only for the order that uses it: the list would redraw after every song otherwise.
    val lastPlayed = if (sort == AlbumSort.RECENTLY_PLAYED) lastPlayed(libraryId) else flowOf(emptyMap())
    return combine(byName, lastPlayed) { albums, played -> sortedAlbums(albums, sort, played) }
      .flowOn(Dispatchers.Default)
  }

  private fun lastPlayed(libraryId: Int): Flow<Map<String, Long>> =
    browseDao.observeAlbumsPlayed(libraryId)
      .map { rows -> rows.associate { it.albumId to it.lastPlayedAtEpochMs } }
      .distinctUntilChanged()

  // `libraryId` is required, not folded into `artistId`: Navidrome artist ids are global, so the
  // same artist id can genuinely exist in two libraries (see `ArtistEntity`'s own doc) and only
  // the caller's own scope decides which library's album list this should return.
  fun albumsByArtist(libraryId: Int, artistId: String): Flow<List<Album>> =
    browseDao.observeAlbumsByArtist(libraryId, artistId).map { rows -> rows.map(MirrorMapper::album) }

  /** The albums the artist only has a song on. In [albumsByArtist] are the ones they made. */
  fun albumsFeaturing(libraryId: Int, artistId: String): Flow<List<Album>> =
    browseDao.observeAlbumsFeaturing(libraryId, artistId).map { rows -> rows.map(MirrorMapper::album) }

  /** The artist's own albums from start to end, and their songs on other people's albums. */
  suspend fun songsByArtist(libraryId: Int, artistId: String): List<Song> =
    browseDao.songsByArtist(libraryId, artistId).map(MirrorMapper::song)

  suspend fun artistName(libraryId: Int, artistId: String): String? =
    browseDao.artistName(libraryId, artistId)

  fun songs(albumId: String): Flow<List<Song>> =
    browseDao.observeSongs(albumId).map { rows -> rows.map(MirrorMapper::song) }

  suspend fun album(albumId: String): Album? =
    browseDao.findAlbum(albumId)?.let(MirrorMapper::album)

  /**
   * One song by its server id, or `null` when the mirror has never seen it.
   *
   * Unscoped by library, and that is not an oversight: a Subsonic song id is globally unique (see
   * `AlbumEntity`'s own note on which ids are and are not), and the caller that needs this --
   * `BrowseTreeRepository.node` answering `onGetItem` for a bare track id out of a car's persisted
   * recents -- has no library to scope by.
   */
  suspend fun song(songId: String): Song? =
    browseDao.findSong(songId)?.let(MirrorMapper::song)

  /**
   * Searches the mirror within one library: every word of [query] has to be somewhere in a row's
   * name, artist or album, in any order, whatever its case or accents. Best matches first -- see
   * [MirrorSearch] for that order and [SearchText] for what counts as the same word.
   *
   * @param namedOnly only rows one of the words is in the *name* of. What the browse tree asks for:
   *   a car's list for an artist is that artist, not fifty of their songs above it.
   */
  suspend fun search(
    libraryId: Int,
    query: String,
    limit: Int,
    namedOnly: Boolean = false,
  ): SearchResults = SearchResults(
    artists = MirrorSearch.artists(libraryId, query, limit)
      ?.let { browseDao.searchArtists(it) }.orEmpty().map(MirrorMapper::artist),
    albums = MirrorSearch.albums(libraryId, query, limit, namedOnly)
      ?.let { browseDao.searchAlbums(it) }.orEmpty().map(MirrorMapper::album),
    songs = MirrorSearch.songs(libraryId, query, limit, namedOnly)
      ?.let { browseDao.searchSongs(it) }.orEmpty().map(MirrorMapper::song),
  )

  /** An authenticated cover-art URL for the current server. */
  suspend fun coverArtUrl(coverArtId: String, sizePx: Int?): String =
    sourceProvider.current().coverArtUrl(coverArtId, sizePx)
}
