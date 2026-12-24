package io.github.helios57.nitrosonic.database.entity

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A playlist the listener asked to keep on the phone, audio and all.
 *
 * Separate from [PlaylistEntity], the stored copy every playlist has: that one is dropped when the
 * server drops the playlist, and this one stays until the listener removes it. Its songs follow
 * that copy's, but only when there is a connection to fetch the new ones over; see
 * `OfflineDownloads`.
 */
@Entity(tableName = "offline_playlists")
data class OfflinePlaylistEntity(
  @PrimaryKey val id: String,
  val name: String,
  val songCount: Int,
  val durationSeconds: Int,
  val owner: String?,
  val coverArtId: String?,
  val savedAtEpochMs: Long,
)

/** A saved playlist's song order. The songs themselves are read from the library mirror. */
@Entity(
  tableName = "offline_playlist_songs",
  primaryKeys = ["playlistId", "position"],
  indices = [Index("songId")],
)
data class OfflinePlaylistSongEntity(
  val playlistId: String,
  val position: Int,
  val songId: String,
)

/**
 * One row per song any saved playlist holds, and whether its audio is on the phone yet. Per song
 * rather than per entry: a song in two saved playlists is downloaded once.
 *
 * [asked] is false for a song that came in because the playlist on the server has it by now. Nobody
 * asked for that one, so it is not fetched over mobile data.
 */
@Entity(tableName = "offline_songs")
data class OfflineSongEntity(
  @PrimaryKey val songId: String,
  val downloaded: Boolean,
  @ColumnInfo(defaultValue = "1") val asked: Boolean,
)

/** A song that is still to be fetched, with what fetching it takes. */
data class PendingSongRow(
  val songId: String,
  val title: String,
  val suffix: String?,
  val asked: Boolean,
)

/** A saved playlist and how much of it is on the phone. */
data class OfflinePlaylistRow(
  @Embedded val playlist: OfflinePlaylistEntity,
  val total: Int,
  val downloaded: Int,
)
