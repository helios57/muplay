package io.github.helios57.nitrosonic.database.entity

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Relation

/**
 * One of the server's playlists as it was last listed, so the playlist screens have something to
 * draw before -- and without -- an answer from the server. Written by `PlaylistRepository` only.
 *
 * Not `offline_playlists`: that table is what the listener *asked* to keep, audio and all, and it
 * survives the playlist being deleted on the server. This one is a cache and follows the server.
 */
@Entity(tableName = "playlists")
data class PlaylistEntity(
  @PrimaryKey val id: String,
  /** Where the server listed it. Its order is the server's to choose, so it is kept, not sorted. */
  val position: Int,
  val name: String,
  val songCount: Int,
  val durationSeconds: Int,
  val owner: String?,
  val coverArtId: String?,
  /** False until the songs have been read once: "not read yet" must not look like "empty". */
  val songsRead: Boolean = false,
  /**
   * The `Playlist.changed` the stored songs were read under. A listing that says something else
   * means they are out of date; null, from a server that sends no stamp, means they always are.
   */
  val songsStamp: String? = null,
  val readOnly: Boolean = false,
)

/**
 * One entry of a stored playlist, in the playlist's order; the same song may be in it twice.
 *
 * A whole row and not just an id, because a song added to the server since the last library sync is
 * not in `songs` yet and still has to be shown and played.
 */
@Entity(tableName = "playlist_songs", primaryKeys = ["playlistId", "position"])
data class PlaylistSongEntity(
  val playlistId: String,
  val position: Int,
  val songId: String,
  val title: String,
  val albumId: String?,
  val albumName: String?,
  val artistId: String?,
  val artistName: String?,
  val trackNumber: Int?,
  val discNumber: Int?,
  val durationSeconds: Int,
  val suffix: String?,
  val coverArtId: String?,
  val replayGainTrackDb: Float?,
  val replayGainAlbumDb: Float?,
  val replayGainPeak: Float?,
)

/** An entry beside the library's own row for that song, which wins when there is one. */
data class PlaylistSongRow(
  @Embedded val entry: PlaylistSongEntity,
  @Relation(parentColumn = "songId", entityColumn = "id")
  val mirrored: SongEntity?,
)

/** A playlist and its entries, in no particular order -- a relation has none. */
data class PlaylistWithSongRows(
  @Embedded val playlist: PlaylistEntity,
  @Relation(entity = PlaylistSongEntity::class, parentColumn = "id", entityColumn = "playlistId")
  val songs: List<PlaylistSongRow>,
)

/** One library a playlist has a song in. */
data class PlaylistLibraryRow(val playlistId: String, val libraryId: Int)
