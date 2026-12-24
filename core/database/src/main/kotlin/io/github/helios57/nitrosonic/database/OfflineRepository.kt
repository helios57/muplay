package io.github.helios57.nitrosonic.database

import io.github.helios57.nitrosonic.database.dao.OfflineDao
import io.github.helios57.nitrosonic.database.entity.OfflinePlaylistEntity
import io.github.helios57.nitrosonic.database.entity.OfflinePlaylistRow
import io.github.helios57.nitrosonic.database.entity.OfflinePlaylistSongEntity
import io.github.helios57.nitrosonic.database.entity.PendingSongRow
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.Song
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** A playlist kept on the phone, and how much of its audio has arrived. */
data class OfflinePlaylist(val playlist: Playlist, val total: Int, val downloaded: Int) {
  val isComplete: Boolean get() = total > 0 && downloaded >= total
}

/**
 * **Which playlists are kept on the phone, and which of their songs are downloaded.**
 *
 * Bookkeeping only. The audio lives in `:core:media`'s offline cache, under each song's id; this
 * repository says which ids belong there, and hands back the ids nothing needs any more so the
 * caller can delete their bytes.
 */
@Singleton
class OfflineRepository @Inject constructor(
  private val dao: OfflineDao,
  private val clock: Clock,
) {

  fun observe(): Flow<List<OfflinePlaylist>> = dao.observe().map { rows -> rows.map(::toModel) }

  suspend fun playlist(playlistId: String): Playlist? = dao.playlist(playlistId)?.toPlaylist()

  /** The saved songs, in the playlist's order, read from the mirror -- no connection needed. */
  suspend fun songs(playlistId: String): List<Song> = dao.songs(playlistId).map(MirrorMapper::song)

  /** Keeps [playlist] with [songs] as its order. Returns song ids no saved playlist holds any more. */
  suspend fun save(playlist: Playlist, songs: List<Song>): List<String> = dao.save(
    OfflinePlaylistEntity(
      id = playlist.id,
      name = playlist.name,
      songCount = songs.size,
      durationSeconds = songs.sumOf { it.durationSeconds },
      owner = playlist.owner,
      coverArtId = playlist.coverArtId,
      savedAtEpochMs = clock.millis(),
    ),
    songs.mapIndexed { index, song -> OfflinePlaylistSongEntity(playlist.id, index, song.id) },
  )

  /** Forgets [playlistId]. Returns the song ids whose audio can now be deleted. */
  suspend fun remove(playlistId: String): List<String> = dao.remove(playlistId)

  /**
   * Brings the saved playlists in line with what [PlaylistRepository] last read of them, and returns
   * the song ids whose audio can now be deleted. One the server deleted stays: the listener asked
   * for it, and only the listener lets go of it.
   */
  suspend fun followServer(): List<String> = dao.followServer()

  /** Songs a saved playlist holds whose audio is not on the phone yet, always in the same order. */
  suspend fun pending(): List<PendingSongRow> = dao.pending()

  suspend fun downloadedIds(): Set<String> = dao.downloadedIds().toSet()

  /** Every song a saved playlist holds, whether or not its audio has arrived. */
  suspend fun heldIds(): Set<String> = dao.heldIds().toSet()

  /**
   * Records [songId]'s audio as on the phone. False when no saved playlist holds it any more -- it
   * was removed while it downloaded -- and the caller should delete the bytes it just wrote.
   */
  suspend fun markDownloaded(songId: String): Boolean = dao.markDownloaded(songId) > 0

  suspend fun clear() = dao.clear()

  private fun toModel(row: OfflinePlaylistRow) =
    OfflinePlaylist(row.playlist.toPlaylist(), total = row.total, downloaded = row.downloaded)

  private fun OfflinePlaylistEntity.toPlaylist() = Playlist(
    id = id,
    name = name,
    songCount = songCount,
    durationSeconds = durationSeconds,
    owner = owner,
    coverArtId = coverArtId,
  )
}
