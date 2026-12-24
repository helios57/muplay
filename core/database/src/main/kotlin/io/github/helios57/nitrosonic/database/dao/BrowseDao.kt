package io.github.helios57.nitrosonic.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.sqlite.db.SupportSQLiteQuery
import io.github.helios57.nitrosonic.database.entity.AlbumEntity
import io.github.helios57.nitrosonic.database.entity.AlbumPlayedRow
import io.github.helios57.nitrosonic.database.entity.ArtistEntity
import io.github.helios57.nitrosonic.database.entity.SongEntity
import kotlinx.coroutines.flow.Flow

/** Row counts either side of one [BrowseDao.replaceLibraryContents] call. */
data class MirrorReplacement(
  val artistsBefore: Int,
  val artistsAfter: Int,
  val albumsBefore: Int,
  val albumsAfter: Int,
  val songsBefore: Int,
  val songsAfter: Int,
)

/**
 * Every read the browse UI makes, and the one write the sync engine makes.
 *
 * **Every query takes a `libraryId`** except `observeSongs(albumId)`, whose `albumId` is already
 * known to belong to one library. `observeAlbumsByArtist` takes **both**: Navidrome artist ids are
 * global, so `artistId` alone cannot scope by library the way `albumId` can — see `ArtistEntity`'s
 * own doc for the two live bugs an unscoped version of this query and a bare-`id` primary key
 * produced. The absence of a "give me everything" query elsewhere is still the point.
 */
@Dao
abstract class BrowseDao {

  @Query("SELECT * FROM artists WHERE libraryId = :libraryId ORDER BY sortName")
  abstract fun observeArtists(libraryId: Int): Flow<List<ArtistEntity>>

  @Query("SELECT * FROM albums WHERE libraryId = :libraryId ORDER BY sortName")
  abstract fun observeAlbums(libraryId: Int): Flow<List<AlbumEntity>>

  @Query("SELECT * FROM albums WHERE libraryId = :libraryId AND artistId = :artistId ORDER BY sortName")
  abstract fun observeAlbumsByArtist(libraryId: Int, artistId: String): Flow<List<AlbumEntity>>

  /** The albums [artistId] has a song on without being the album's own artist: samplers, duets. */
  @Query(
    "SELECT * FROM albums WHERE libraryId = :libraryId AND artistId IS NOT :artistId AND id IN " +
      "(SELECT albumId FROM songs WHERE libraryId = :libraryId AND artistId = :artistId) " +
      "ORDER BY sortName",
  )
  abstract fun observeAlbumsFeaturing(libraryId: Int, artistId: String): Flow<List<AlbumEntity>>

  /** Everything on the albums [artistId] made, and their songs on other people's. */
  @Query(
    "SELECT s.* FROM songs s LEFT JOIN albums a ON a.id = s.albumId " +
      "WHERE s.libraryId = :libraryId AND (s.artistId = :artistId OR a.artistId = :artistId) " +
      "ORDER BY a.sortName, s.albumId, COALESCE(s.discNumber, 0), COALESCE(s.trackNumber, 0), s.sortTitle",
  )
  abstract suspend fun songsByArtist(libraryId: Int, artistId: String): List<SongEntity>

  /** The name an artist goes by: from their own albums, or else from one of their songs. */
  @Query(
    "SELECT name FROM artists WHERE libraryId = :libraryId AND id = :artistId UNION ALL " +
      "SELECT artistName FROM songs WHERE libraryId = :libraryId AND artistId = :artistId " +
      "AND artistName IS NOT NULL LIMIT 1",
  )
  abstract suspend fun artistName(libraryId: Int, artistId: String): String?

  @Query(
    "SELECT s.albumId AS albumId, MAX(p.lastPlayedAtEpochMs) AS lastPlayedAtEpochMs " +
      "FROM song_plays p JOIN songs s ON s.id = p.songId " +
      "WHERE s.libraryId = :libraryId AND s.albumId IS NOT NULL GROUP BY s.albumId",
  )
  abstract fun observeAlbumsPlayed(libraryId: Int): Flow<List<AlbumPlayedRow>>

  @Query(
    "SELECT * FROM songs WHERE albumId = :albumId " +
      "ORDER BY COALESCE(discNumber, 0), COALESCE(trackNumber, 0), sortTitle",
  )
  abstract fun observeSongs(albumId: String): Flow<List<SongEntity>>

  @Query("SELECT * FROM albums WHERE id = :albumId")
  abstract suspend fun findAlbum(albumId: String): AlbumEntity?

  /**
   * One song by its server id. Backs `BrowseTreeRepository.node` for a `BrowseId.Track`, which is
   * what a controller sends to `onGetItem` for a row it already has.
   *
   * A single-row lookup rather than "fetch the album's songs and find it": a track id arrives from
   * a car's persisted recents with no album attached, so there is nothing to scope it by, and the
   * alternative would be a full album read per row a head unit refreshes.
   */
  @Query("SELECT * FROM songs WHERE id = :songId")
  abstract suspend fun findSong(songId: String): SongEntity?

  /**
   * Every song in [libraryIds], grouped by album and ordered inside it exactly as
   * [observeSongs] orders one album's.
   *
   * Takes a **list of library ids** and not nothing, so this is not the "give me everything" query
   * this class's own doc rules out -- the caller has already decided which libraries it means, and
   * for the one production caller that is the set the user tagged `AUDIOBOOKS`.
   *
   * One query rather than one per book: the bookshelf needs every book's file list to know where a
   * listener is, and a car asks for the shelf on every connect.
   */
  @Query(
    "SELECT * FROM songs WHERE libraryId IN (:libraryIds) " +
      "ORDER BY albumId, COALESCE(discNumber, 0), COALESCE(trackNumber, 0), sortTitle",
  )
  abstract suspend fun songsInLibraries(libraryIds: List<Int>): List<SongEntity>

  // The three searches. `MirrorSearch` builds the statements, and a raw query because the number of
  // words to match is not known when this file is compiled; each still names the one library it may
  // read, as every other query here does.
  @RawQuery
  abstract suspend fun searchArtists(query: SupportSQLiteQuery): List<ArtistEntity>

  @RawQuery
  abstract suspend fun searchAlbums(query: SupportSQLiteQuery): List<AlbumEntity>

  @RawQuery
  abstract suspend fun searchSongs(query: SupportSQLiteQuery): List<SongEntity>

  /**
   * Every mirrored song beneath one folder, at any depth, ordered by path.
   *
   * [pathPattern] comes from `FolderPaths.likePatternFor`, which ends the pattern at a separator
   * so a folder cannot reach a sibling whose name merely begins the same way, and escapes the
   * user's own `%` and `_`. Passing a raw prefix here is a bug that only shows up on a library
   * with a folder named like another folder's start.
   *
   * **`path IS NOT NULL` is doing real work.** Rows mirrored before schema version 8 have no path
   * until the next reconcile, and SQLite's `LIKE` is false for null anyway -- the clause is here
   * to say so out loud, because the alternative reading (that such a row belongs at the root) is
   * the one a reader would otherwise reach for. See [io.github.helios57.nitrosonic.database.MIGRATION_7_8].
   *
   * Recursive by construction: the folder screen counts and lists from this one result rather
   * than issuing a query per folder, and `FolderPaths` -- unit-tested on the fast tier -- is what
   * splits it into subfolders and the tracks lying directly in the folder. One source of truth,
   * so the count beside a folder and the queue that shuffling it builds cannot disagree.
   */
  @Query(
    "SELECT * FROM songs WHERE libraryId = :libraryId AND path IS NOT NULL " +
      "AND path LIKE :pathPattern ESCAPE '\\' ORDER BY path",
  )
  abstract fun observeSongsUnder(libraryId: Int, pathPattern: String): Flow<List<SongEntity>>

  /** [observeSongsUnder] as a one-shot, for shuffling a folder the user is not looking at. */
  @Query(
    "SELECT * FROM songs WHERE libraryId = :libraryId AND path IS NOT NULL " +
      "AND path LIKE :pathPattern ESCAPE '\\' ORDER BY path",
  )
  abstract suspend fun songsUnder(libraryId: Int, pathPattern: String): List<SongEntity>

  /**
   * How many songs in [libraryId] know their path yet.
   *
   * The folder screen needs this to tell "this library has no folders" from "this mirror predates
   * schema version 8 and the reconcile that fills the column has not run yet". Both render as an
   * empty list, and only one of them is worth an explanation.
   */
  @Query("SELECT COUNT(*) FROM songs WHERE libraryId = :libraryId AND path IS NOT NULL")
  abstract fun observePathedSongCount(libraryId: Int): Flow<Int>

  /**
   * Which of [ids] the mirror agrees are songs in [libraryId]. Backs the shuffle scope guard: a
   * song the server returned for a "music" shuffle that this mirror says lives in the audiobook
   * library is dropped rather than played.
   */
  @Query("SELECT id FROM songs WHERE libraryId = :libraryId AND id IN (:ids)")
  abstract suspend fun songIdsInLibrary(libraryId: Int, ids: List<String>): List<String>

  /** The mirror's rows for [ids], in no particular order and possibly fewer than were asked for. */
  @Query("SELECT * FROM songs WHERE id IN (:ids)")
  abstract suspend fun songsByIds(ids: List<String>): List<SongEntity>

  /**
   * The listener's thumb on one track, as it changes.
   *
   * A `Flow`, and observed by the player screen, so that a rating written on one surface is visible
   * on every other one without either knowing about the other. `null` means the mirror has never
   * seen this track -- which is not the same as "no thumb", though both render the same way, and is
   * the state an unsynced track is in.
   */
  @Query("SELECT userRating FROM songs WHERE id = :songId")
  abstract fun observeUserRating(songId: String): Flow<Int?>

  /**
   * Records a rating the app has just written to the server.
   *
   * Write-through, not a source of truth: the server owns the rating, a reconcile re-fetches it,
   * and this exists so the thumb the listener just tapped stays lit without waiting for one. A row
   * the mirror does not have is not created here -- there is nothing to create it from, and the
   * rating is on the server either way.
   */
  @Query("UPDATE songs SET userRating = :userRating WHERE id = :songId")
  abstract suspend fun setUserRating(songId: String, userRating: Int)

  /**
   * Makes the mirror hold **exactly** these rows for one library, in one transaction.
   *
   * Everything the server lists rather than what it says has changed, because Subsonic never
   * reports deletions: there is no delta primitive that can say "this album is gone", so the only
   * reliable way to notice is to keep exactly what the server just listed. Scoped to one library so
   * a failure while reconciling the audiobook library cannot empty the music library.
   *
   * **Only what differs is written.** A server scans on a timer and stamps each scan, so most
   * reconciles find the library as it was. Deleting and inserting every row for those held the
   * database's one writer for seconds and made every open list read itself again.
   *
   * The three `require` checks catch one specific caller bug, not every one: [libraryId] scopes
   * the deletes and the counts, but the inserts write whatever `libraryId` each entity already
   * carries, and nothing about Room or SQLite checks that the two agree. `libraryId` is the
   * *only* link between a track and the user's Music/Audiobooks decision (see this module's own
   * doc), so a caller that built a *non-empty* [artists]/[albums]/[songs] from the wrong
   * library's server pages fails loudly here rather than silently mis-scoping a row the shuffle
   * guard and every browse query then trust.
   *
   * **What the guard cannot catch:** a caller that passes the *wrong* [libraryId] alongside
   * wholly **empty** lists. `List<T>.all {}` is vacuously true on an empty list, and there is no
   * row left to cross-check the id against — genuinely undecidable inside this function, because
   * an empty batch for the wrong library and an empty batch for a library that truly emptied out
   * on the server look identical from here, and the second one must succeed (a server rescan that
   * returns nothing for a folder is not an error). A caller that gets [libraryId] wrong on an
   * empty batch silently wipes the wrong library with no exception and a [MirrorReplacement] that
   * looks perfectly normal. The only place this can be caught is at the call site, by never
   * constructing [libraryId] and the entity lists from different sources — see Task 6's sync
   * engine, which is the one production caller.
   */
  @Transaction
  open suspend fun replaceLibraryContents(
    libraryId: Int,
    artists: List<ArtistEntity>,
    albums: List<AlbumEntity>,
    songs: List<SongEntity>,
  ): MirrorReplacement {
    require(artists.all { it.libraryId == libraryId }) {
      "replaceLibraryContents($libraryId, ...) was given an artist row scoped to a different library"
    }
    require(albums.all { it.libraryId == libraryId }) {
      "replaceLibraryContents($libraryId, ...) was given an album row scoped to a different library"
    }
    require(songs.all { it.libraryId == libraryId }) {
      "replaceLibraryContents($libraryId, ...) was given a song row scoped to a different library"
    }

    val artistsBefore = countArtists(libraryId)
    val albumsBefore = countAlbums(libraryId)
    val songsBefore = countSongs(libraryId)

    (artistIds(libraryId) - artists.mapTo(HashSet()) { it.id })
      .chunked(ROWS_AT_ONCE).forEach { deleteArtists(libraryId, it) }
    (albumIds(libraryId) - albums.mapTo(HashSet()) { it.id })
      .chunked(ROWS_AT_ONCE).forEach { deleteAlbums(it) }
    (songIds(libraryId) - songs.mapTo(HashSet()) { it.id })
      .chunked(ROWS_AT_ONCE).forEach { deleteSongs(it) }

    // `associateBy` first: a row listed twice is stored as it was listed last, as it always was. A
    // comparison of each on its own would leave the first one standing where the second is what is
    // already stored.
    artists.associateBy { it.id }.values.chunked(ROWS_AT_ONCE).forEach { rows ->
      insertArtists(rows - artistsByIds(libraryId, rows.map { it.id }).toSet())
    }
    // By id alone, not within the library: an album or a song that moved here from another library
    // is a row that differs, and is taken over.
    albums.associateBy { it.id }.values.chunked(ROWS_AT_ONCE).forEach { rows ->
      insertAlbums(rows - albumsByIds(rows.map { it.id }).toSet())
    }
    songs.associateBy { it.id }.values.chunked(ROWS_AT_ONCE).forEach { rows ->
      insertSongs(rows - songsByIds(rows.map { it.id }).toSet())
    }

    return MirrorReplacement(
      artistsBefore = artistsBefore,
      artistsAfter = countArtists(libraryId),
      albumsBefore = albumsBefore,
      albumsAfter = countAlbums(libraryId),
      songsBefore = songsBefore,
      songsAfter = countSongs(libraryId),
    )
  }

  /** Every library's songs, albums and artists, for a sign-out. See `AccountReset`. */
  @Transaction
  open suspend fun clearMirror() {
    deleteAllSongs()
    deleteAllAlbums()
    deleteAllArtists()
  }

  @Query("DELETE FROM songs")
  protected abstract suspend fun deleteAllSongs()

  @Query("DELETE FROM albums")
  protected abstract suspend fun deleteAllAlbums()

  @Query("DELETE FROM artists")
  protected abstract suspend fun deleteAllArtists()

  @Query("SELECT COUNT(*) FROM artists WHERE libraryId = :libraryId")
  protected abstract suspend fun countArtists(libraryId: Int): Int

  @Query("SELECT COUNT(*) FROM albums WHERE libraryId = :libraryId")
  protected abstract suspend fun countAlbums(libraryId: Int): Int

  @Query("SELECT COUNT(*) FROM songs WHERE libraryId = :libraryId")
  protected abstract suspend fun countSongs(libraryId: Int): Int

  @Query("SELECT id FROM artists WHERE libraryId = :libraryId")
  protected abstract suspend fun artistIds(libraryId: Int): List<String>

  @Query("SELECT id FROM albums WHERE libraryId = :libraryId")
  protected abstract suspend fun albumIds(libraryId: Int): List<String>

  @Query("SELECT id FROM songs WHERE libraryId = :libraryId")
  protected abstract suspend fun songIds(libraryId: Int): List<String>

  @Query("SELECT * FROM artists WHERE libraryId = :libraryId AND id IN (:ids)")
  protected abstract suspend fun artistsByIds(libraryId: Int, ids: List<String>): List<ArtistEntity>

  @Query("SELECT * FROM albums WHERE id IN (:ids)")
  protected abstract suspend fun albumsByIds(ids: List<String>): List<AlbumEntity>

  @Query("DELETE FROM artists WHERE libraryId = :libraryId AND id IN (:ids)")
  protected abstract suspend fun deleteArtists(libraryId: Int, ids: List<String>)

  @Query("DELETE FROM albums WHERE id IN (:ids)")
  protected abstract suspend fun deleteAlbums(ids: List<String>)

  @Query("DELETE FROM songs WHERE id IN (:ids)")
  protected abstract suspend fun deleteSongs(ids: List<String>)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  protected abstract suspend fun insertArtists(artists: List<ArtistEntity>)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  protected abstract suspend fun insertAlbums(albums: List<AlbumEntity>)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  protected abstract suspend fun insertSongs(songs: List<SongEntity>)

  private companion object {
    /** Below the 999 variables an SQLite statement may have on the oldest supported Android. */
    const val ROWS_AT_ONCE = 500
  }
}
