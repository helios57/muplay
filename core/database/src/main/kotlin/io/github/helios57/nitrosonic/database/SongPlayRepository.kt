package io.github.helios57.nitrosonic.database

import io.github.helios57.nitrosonic.database.dao.BrowseDao
import io.github.helios57.nitrosonic.database.dao.SongPlayDao
import io.github.helios57.nitrosonic.database.entity.KeptSongsUsage
import io.github.helios57.nitrosonic.database.entity.SongPlayRow
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.Song
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

/**
 * **How often each song was played on this phone, and which ones are kept because of it.**
 *
 * Bookkeeping only, like [OfflineRepository] beside it: the audio lives in `:core:media`'s offline
 * cache, and what counts as a play and what is worth keeping are decided there too.
 */
@Singleton
class SongPlayRepository @Inject constructor(
  private val dao: SongPlayDao,
  private val browseDao: BrowseDao,
  private val clock: Clock,
) {

  fun usage(): Flow<KeptSongsUsage> = dao.usage()

  suspend fun all(): List<SongPlayRow> = dao.rows(LibraryRole.AUDIOBOOKS)

  suspend fun song(songId: String): Song? =
    browseDao.songsByIds(listOf(songId)).firstOrNull()?.let(MirrorMapper::song)

  suspend fun recordPlay(songId: String) = dao.recordPlay(songId, clock.millis())

  /** The songs whose audio is here, or on its way, because they are played often. */
  suspend fun keptIds(): Set<String> = dao.keptIds().toSet()

  /** To be called before the first byte is written: see `SongPlayEntity.kept`. */
  suspend fun startKeeping(songId: String): Boolean = dao.startKeeping(songId) > 0

  /** The whole song is here. False when it is no longer wanted -- it was cleared meanwhile. */
  suspend fun finishKeeping(songId: String, sizeBytes: Long): Boolean =
    dao.setSize(songId, sizeBytes) > 0

  suspend fun stopKeeping(songId: String) = dao.stopKeeping(songId)

  /** Forgets every count, and with them every reason to keep a song. */
  suspend fun clear() = dao.clear()
}
