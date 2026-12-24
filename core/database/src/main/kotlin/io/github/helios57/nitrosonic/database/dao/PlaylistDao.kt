package io.github.helios57.nitrosonic.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import io.github.helios57.nitrosonic.database.entity.PlaylistEntity
import io.github.helios57.nitrosonic.database.entity.PlaylistLibraryRow
import io.github.helios57.nitrosonic.database.entity.PlaylistSongEntity
import io.github.helios57.nitrosonic.database.entity.PlaylistWithSongRows
import kotlinx.coroutines.flow.Flow

/** The stored playlists. `PlaylistRepository` decides what goes in; nothing here talks to a server. */
@Dao
abstract class PlaylistDao {

  @Query("SELECT * FROM playlists ORDER BY position")
  abstract fun observeAll(): Flow<List<PlaylistEntity>>

  /**
   * Which libraries each stored playlist has a song in.
   *
   * Joined when it is read rather than stored beside the playlist: which library a song is in is
   * the mirror's to say, so an entry a sync has only just brought in places its playlist by itself,
   * with no request and nothing to keep up to date.
   */
  @Query(
    "SELECT DISTINCT e.playlistId, m.libraryId FROM playlist_songs e JOIN songs m ON m.id = e.songId",
  )
  abstract fun observeLibraries(): Flow<List<PlaylistLibraryRow>>

  /** One playlist, or null when it is not stored or its songs have never been read. */
  @Transaction
  @Query("SELECT * FROM playlists WHERE id = :playlistId AND songsRead")
  abstract fun observe(playlistId: String): Flow<PlaylistWithSongRows?>

  /**
   * Makes the stored list the server's: its playlists, its order, its names, and nothing it no
   * longer has. What is known about each one's songs is kept -- only [storeSongs] replaces that.
   */
  @Transaction
  open suspend fun replaceListing(listed: List<PlaylistEntity>) {
    val stored = all().associateBy { it.id }
    upsert(
      listed.map { playlist ->
        val known = stored[playlist.id] ?: return@map playlist
        playlist.copy(songsRead = known.songsRead, songsStamp = known.songsStamp)
      },
    )
    (stored.keys - listed.map { it.id }.toSet()).forEach { remove(it) }
  }

  /**
   * Replaces one playlist and its songs. It keeps the place it has in the list, and goes to the end
   * when it has none -- one this app has just created, which the next listing puts in order.
   */
  @Transaction
  open suspend fun storeSongs(playlist: PlaylistEntity, songs: List<PlaylistSongEntity>) {
    upsert(listOf(playlist.copy(position = positionOf(playlist.id) ?: nextPosition())))
    deleteSongs(playlist.id)
    insertSongs(songs)
  }

  @Transaction
  open suspend fun remove(playlistId: String) {
    deleteSongs(playlistId)
    delete(playlistId)
  }

  @Transaction
  open suspend fun clear() {
    deleteAllSongs()
    deleteAll()
  }

  @Query("SELECT * FROM playlists")
  abstract suspend fun all(): List<PlaylistEntity>

  @Query("SELECT position FROM playlists WHERE id = :playlistId")
  protected abstract suspend fun positionOf(playlistId: String): Int?

  @Query("SELECT COALESCE(MAX(position) + 1, 0) FROM playlists")
  protected abstract suspend fun nextPosition(): Int

  @Upsert
  protected abstract suspend fun upsert(playlists: List<PlaylistEntity>)

  @Insert
  protected abstract suspend fun insertSongs(songs: List<PlaylistSongEntity>)

  @Query("DELETE FROM playlist_songs WHERE playlistId = :playlistId")
  protected abstract suspend fun deleteSongs(playlistId: String)

  @Query("DELETE FROM playlists WHERE id = :playlistId")
  protected abstract suspend fun delete(playlistId: String)

  @Query("DELETE FROM playlist_songs")
  protected abstract suspend fun deleteAllSongs()

  @Query("DELETE FROM playlists")
  protected abstract suspend fun deleteAll()
}
