package io.github.helios57.nitrosonic.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import io.github.helios57.nitrosonic.database.entity.KeptSongsUsage
import io.github.helios57.nitrosonic.database.entity.SongPlayEntity
import io.github.helios57.nitrosonic.database.entity.SongPlayRow
import io.github.helios57.nitrosonic.model.LibraryRole
import kotlinx.coroutines.flow.Flow

@Dao
interface SongPlayDao {

  /**
   * [audiobooks] is always [LibraryRole.AUDIOBOOKS]. A library the listener tags as audiobooks
   * later takes its songs out of the running, whatever was counted before.
   */
  @Query(
    "SELECT p.songId, p.playCount, p.lastPlayedAtEpochMs, p.kept, p.sizeBytes, m.durationSeconds, " +
      "EXISTS (SELECT 1 FROM offline_songs o WHERE o.songId = p.songId) AS inSavedPlaylist " +
      "FROM song_plays p LEFT JOIN songs m ON m.id = p.songId AND m.libraryId NOT IN " +
      "(SELECT musicFolderId FROM libraries WHERE role = :audiobooks)",
  )
  suspend fun rows(audiobooks: LibraryRole): List<SongPlayRow>

  @Query(
    "SELECT COUNT(*) AS songs, COALESCE(SUM(sizeBytes), 0) AS bytes FROM song_plays " +
      "WHERE kept AND sizeBytes IS NOT NULL AND songId NOT IN (SELECT songId FROM offline_songs)",
  )
  fun usage(): Flow<KeptSongsUsage>

  @Query("SELECT songId FROM song_plays WHERE kept")
  suspend fun keptIds(): List<String>

  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun insertIfAbsent(play: SongPlayEntity)

  @Query(
    "UPDATE song_plays SET playCount = playCount + 1, lastPlayedAtEpochMs = :playedAtEpochMs " +
      "WHERE songId = :songId",
  )
  suspend fun increment(songId: String, playedAtEpochMs: Long)

  /** Two statements rather than SQLite's own upsert, which API 26's SQLite does not have. */
  @Transaction
  suspend fun recordPlay(songId: String, playedAtEpochMs: Long) {
    insertIfAbsent(SongPlayEntity(songId, playCount = 0, playedAtEpochMs, kept = false, sizeBytes = null))
    increment(songId, playedAtEpochMs)
  }

  /**
   * Forgets the size with it. A song kept once before still has one, and kept *with* a size means
   * the audio is here: a second download that broke off was taken for a whole song.
   */
  @Query("UPDATE song_plays SET kept = 1, sizeBytes = NULL WHERE songId = :songId")
  suspend fun startKeeping(songId: String): Int

  @Query("UPDATE song_plays SET kept = 0 WHERE songId = :songId")
  suspend fun stopKeeping(songId: String)

  @Query("UPDATE song_plays SET sizeBytes = :sizeBytes WHERE songId = :songId AND kept")
  suspend fun setSize(songId: String, sizeBytes: Long): Int

  @Query("DELETE FROM song_plays")
  suspend fun clear()
}
