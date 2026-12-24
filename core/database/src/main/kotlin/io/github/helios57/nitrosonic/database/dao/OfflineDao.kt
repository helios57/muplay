package io.github.helios57.nitrosonic.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import io.github.helios57.nitrosonic.database.entity.OfflinePlaylistEntity
import io.github.helios57.nitrosonic.database.entity.OfflinePlaylistRow
import io.github.helios57.nitrosonic.database.entity.OfflinePlaylistSongEntity
import io.github.helios57.nitrosonic.database.entity.OfflineSongEntity
import io.github.helios57.nitrosonic.database.entity.PendingSongRow
import io.github.helios57.nitrosonic.database.entity.SongEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface OfflineDao {

  /**
   * Counted over songs the server is known to have, which is what the library mirror and the stored
   * copy of the playlist say. Not the mirror alone: a song added since the last sync is not in it
   * yet, and a playlist kept during the first sync read "On this phone" with nothing of it here. Not
   * every entry either: a song the server removed can never be downloaded, and counting it would
   * leave "9 of 10" on screen forever.
   */
  @Query(
    "SELECT p.*, COUNT(COALESCE(m.id, s.songId)) AS total, " +
      "COALESCE(SUM(CASE WHEN o.downloaded THEN 1 ELSE 0 END), 0) AS downloaded " +
      "FROM offline_playlists p " +
      "LEFT JOIN offline_playlist_songs e ON e.playlistId = p.id " +
      "LEFT JOIN songs m ON m.id = e.songId " +
      "LEFT JOIN playlist_songs s ON s.playlistId = e.playlistId AND s.position = e.position AND s.songId = e.songId " +
      "LEFT JOIN offline_songs o ON o.songId = COALESCE(m.id, s.songId) " +
      "GROUP BY p.id ORDER BY p.name COLLATE NOCASE",
  )
  fun observe(): Flow<List<OfflinePlaylistRow>>

  @Query("SELECT * FROM offline_playlists WHERE id = :playlistId")
  suspend fun playlist(playlistId: String): OfflinePlaylistEntity?

  @Query(
    "SELECT m.* FROM offline_playlist_songs e JOIN songs m ON m.id = e.songId " +
      "WHERE e.playlistId = :playlistId ORDER BY e.position",
  )
  suspend fun songs(playlistId: String): List<SongEntity>

  /** The songs [observe] counts and that are not here yet. */
  @Query(
    "SELECT o.songId, COALESCE(m.title, s.title) AS title, COALESCE(m.suffix, s.suffix) AS suffix, o.asked " +
      "FROM offline_songs o JOIN offline_playlist_songs e ON e.songId = o.songId " +
      "LEFT JOIN songs m ON m.id = e.songId " +
      "LEFT JOIN playlist_songs s ON s.playlistId = e.playlistId AND s.position = e.position AND s.songId = e.songId " +
      "WHERE NOT o.downloaded AND COALESCE(m.id, s.songId) IS NOT NULL GROUP BY o.songId ORDER BY o.songId",
  )
  suspend fun pending(): List<PendingSongRow>

  @Query("SELECT songId FROM offline_songs WHERE downloaded")
  suspend fun downloadedIds(): List<String>

  @Query("SELECT songId FROM offline_songs")
  suspend fun heldIds(): List<String>

  @Upsert
  suspend fun upsertPlaylist(playlist: OfflinePlaylistEntity)

  @Insert
  suspend fun insertEntries(entries: List<OfflinePlaylistSongEntity>)

  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun insertSongs(songs: List<OfflineSongEntity>)

  @Query("DELETE FROM offline_playlist_songs WHERE playlistId = :playlistId")
  suspend fun deleteEntries(playlistId: String)

  @Query("DELETE FROM offline_playlists WHERE id = :playlistId")
  suspend fun deletePlaylist(playlistId: String)

  @Query("SELECT songId FROM offline_songs WHERE songId NOT IN (SELECT songId FROM offline_playlist_songs)")
  suspend fun orphans(): List<String>

  /** Exactly what [orphans] returns, asked again rather than passed in: a query on an older phone
   *  takes 999 values, and a playlist can hold more songs than that. */
  @Query("DELETE FROM offline_songs WHERE songId NOT IN (SELECT songId FROM offline_playlist_songs)")
  suspend fun deleteOrphans()

  @Query(
    "UPDATE offline_songs SET asked = 1 " +
      "WHERE songId IN (SELECT songId FROM offline_playlist_songs WHERE playlistId = :playlistId)",
  )
  suspend fun askForSongsOf(playlistId: String)

  @Query("UPDATE offline_songs SET downloaded = 1 WHERE songId = :songId")
  suspend fun markDownloaded(songId: String): Int

  /** Saving again replaces the song order: the playlist may have changed on the server since. */
  @Transaction
  suspend fun save(
    playlist: OfflinePlaylistEntity,
    entries: List<OfflinePlaylistSongEntity>,
  ): List<String> {
    upsertPlaylist(playlist)
    deleteEntries(playlist.id)
    insertEntries(entries)
    insertSongs(entries.map { OfflineSongEntity(it.songId, downloaded = false, asked = true) })
    askForSongsOf(playlist.id)
    return orphans().also { deleteOrphans() }
  }

  /** Forgets a playlist, and returns the songs no other saved playlist holds. */
  @Transaction
  suspend fun remove(playlistId: String): List<String> {
    deleteEntries(playlistId)
    deletePlaylist(playlistId)
    return orphans().also { deleteOrphans() }
  }

  /**
   * The saved playlists whose stored server copy has other songs by now, or the same ones in another
   * order. Not one the server deleted, and not one whose songs were never read: neither has a copy.
   */
  @Query(
    "SELECT s.id FROM playlists s JOIN offline_playlists k ON k.id = s.id WHERE s.songsRead AND (" +
      "(SELECT COUNT(*) FROM playlist_songs WHERE playlistId = s.id) <> " +
      "(SELECT COUNT(*) FROM offline_playlist_songs WHERE playlistId = s.id) OR EXISTS (" +
      "SELECT 1 FROM playlist_songs n WHERE n.playlistId = s.id AND NOT EXISTS (" +
      "SELECT 1 FROM offline_playlist_songs o WHERE o.playlistId = n.playlistId " +
      "AND o.position = n.position AND o.songId = n.songId)))",
  )
  suspend fun changedOnServer(): List<String>

  @Query(
    "INSERT OR REPLACE INTO offline_playlists " +
      "(id, name, songCount, durationSeconds, owner, coverArtId, savedAtEpochMs) " +
      "SELECT s.id, s.name, s.songCount, s.durationSeconds, s.owner, s.coverArtId, k.savedAtEpochMs " +
      "FROM playlists s JOIN offline_playlists k ON k.id = s.id WHERE s.id = :playlistId",
  )
  suspend fun copyPlaylistFromServer(playlistId: String)

  @Query(
    "INSERT INTO offline_playlist_songs (playlistId, position, songId) " +
      "SELECT playlistId, position, songId FROM playlist_songs WHERE playlistId = :playlistId",
  )
  suspend fun copyEntriesFromServer(playlistId: String)

  @Query(
    "INSERT OR IGNORE INTO offline_songs (songId, downloaded, asked) " +
      "SELECT songId, 0, 0 FROM offline_playlist_songs WHERE playlistId = :playlistId",
  )
  suspend fun wantSongsOf(playlistId: String)

  /**
   * Makes every saved playlist what the server's copy of it has become, and returns the songs no
   * saved playlist holds any more. The audio of a song that is still in one stays.
   */
  @Transaction
  suspend fun followServer(): List<String> {
    for (playlistId in changedOnServer()) {
      copyPlaylistFromServer(playlistId)
      deleteEntries(playlistId)
      copyEntriesFromServer(playlistId)
      wantSongsOf(playlistId)
    }
    return orphans().also { deleteOrphans() }
  }

  @Query("DELETE FROM offline_playlist_songs")
  suspend fun clearEntries()

  @Query("DELETE FROM offline_playlists")
  suspend fun clearPlaylists()

  @Query("DELETE FROM offline_songs")
  suspend fun clearSongs()

  @Transaction
  suspend fun clear() {
    clearEntries()
    clearPlaylists()
    clearSongs()
  }
}
