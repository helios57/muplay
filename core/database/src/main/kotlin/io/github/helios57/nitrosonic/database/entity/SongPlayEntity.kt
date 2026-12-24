package io.github.helios57.nitrosonic.database.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * How often one music track was really listened to on this phone, and whether its audio is kept
 * because of that. Never sent anywhere.
 *
 * [kept] is set *before* the audio is fetched, so a download that stops half-way still has an owner
 * and can be found and deleted later. [sizeBytes] is known once the whole song is here, and survives
 * the audio being evicted, until it is fetched again: deciding whether a song fits must not need a
 * download.
 */
@Entity(tableName = "song_plays")
data class SongPlayEntity(
  @PrimaryKey val songId: String,
  val playCount: Int,
  val lastPlayedAtEpochMs: Long,
  val kept: Boolean,
  val sizeBytes: Long?,
)

/** A [SongPlayEntity] with what deciding about it needs from the library and the saved playlists. */
data class SongPlayRow(
  val songId: String,
  val playCount: Int,
  val lastPlayedAtEpochMs: Long,
  val kept: Boolean,
  val sizeBytes: Long?,
  /** Null when the library no longer has this song as music. */
  val durationSeconds: Int?,
  /** A saved playlist holds this song's audio anyway. */
  val inSavedPlaylist: Boolean,
)

/** What the songs kept for their play count take up, beyond what saved playlists hold anyway. */
data class KeptSongsUsage(val songs: Int, val bytes: Long)
