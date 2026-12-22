package io.github.helios57.muplay.database

import io.github.helios57.muplay.database.dao.PlaylistDao
import io.github.helios57.muplay.model.Playlist
import io.github.helios57.muplay.model.PlaylistWithSongs
import io.github.helios57.muplay.network.SubsonicErrorException
import io.github.helios57.muplay.network.SubsonicSource
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/**
 * The playlists as they are stored on this phone.
 *
 * @property libraries the libraries each playlist has songs in, by playlist id. **No entry means
 *   "could not place it"**, never "in no library": the playlist is empty, its songs have not been
 *   read yet, or the mirror has not seen any of them. See `playlistsContent` for what a filter
 *   does with that.
 */
data class StoredPlaylists(
  val playlists: List<Playlist>,
  val libraries: Map<String, Set<Int>>,
)

/**
 * The user's server-side playlists: **shown from the phone, kept up to date from the server.**
 *
 * They used to be read from the server on every visit, one request for the list and one more per
 * playlist to find out which library it belongs to, with nothing on the screen until the last of
 * them had answered. Now [observe] serves what is stored, at once and without a connection, and the
 * two `refresh` calls bring that up to date; whoever is observing sees the difference, if any.
 *
 * `SyncEngine` does not do this, because its trigger does not cover it: editing a playlist is not a
 * library rescan and moves no `lastScan`. What a playlist has instead is its own
 * [Playlist.changed] stamp, and only the ones whose stamp moved are read again.
 *
 * ### Which library a playlist is in is worked out here, because the server does not say
 *
 * `getPlaylists` accepts `musicFolderId` and ignores it -- measured against the CI Navidrome with
 * one playlist holding a music track and another holding an audiobook chapter, both of which came
 * back for both libraries -- and no `getPlaylist` entry names a library either. The stored entries
 * joined with the library mirror do.
 */
@Singleton
class PlaylistRepository @Inject constructor(
  private val dao: PlaylistDao,
  private val sourceProvider: SubsonicSourceProvider,
) {

  /** One [refresh] of the list at a time: two would read every changed playlist twice. */
  private val refreshing = Mutex()

  /** Guards [account], and with it every write. */
  private val writing = Mutex()

  /** Moves on when [clear] does, so an answer asked for before a sign-out is not stored after it. */
  private var account = 0

  fun observe(): Flow<StoredPlaylists> =
    combine(dao.observeAll(), dao.observeLibraries()) { playlists, libraries ->
      StoredPlaylists(playlists.map(PlaylistMapper::playlist), PlaylistMapper.libraries(libraries))
    }.distinctUntilChanged()

  /**
   * One playlist and its songs in the playlist's order, or null when they are not stored.
   *
   * @param fallbackLibraryId the library to put a song in that the mirror has not seen yet.
   */
  fun observe(playlistId: String, fallbackLibraryId: Int): Flow<PlaylistWithSongs?> =
    dao.observe(playlistId)
      .map { row -> row?.let { PlaylistMapper.playlistWithSongs(it, fallbackLibraryId) } }
      .distinctUntilChanged()

  /**
   * Asks the server for its playlists, stores the list, then reads the songs of each one that is
   * new or has changed. Returns how many the server listed.
   *
   * Throws when the *list* cannot be had, and what is stored stays as it was. A single playlist
   * that cannot be read costs the others nothing: it keeps the songs and the stamp it had, so the
   * next refresh asks for it again.
   */
  suspend fun refresh(): Int = refreshing.withLock {
    val asked = currentAccount()
    val source = sourceProvider.current()
    val listed = source.getPlaylists()
    store(asked) { dao.replaceListing(PlaylistMapper.listing(listed)) }

    val gate = Semaphore(PARALLEL_READS)
    coroutineScope {
      for (playlist in PlaylistMapper.outdated(listed, dao.all())) {
        launch { gate.withPermit { readQuietly(asked, source, playlist) } }
      }
    }
    listed.size
  }

  /**
   * Reads one playlist again, whatever its stamp says -- the playlist on screen, or one this app
   * has just edited. Throws when the server cannot give it. One it no longer has is forgotten.
   */
  suspend fun refresh(playlistId: String) {
    val asked = currentAccount()
    read(asked, sourceProvider.current(), playlistId) { it.changed }
  }

  /** Forgets every stored playlist: they are the account's, not the phone's. See [AccountReset]. */
  suspend fun clear() = writing.withLock {
    account++
    dao.clear()
  }

  private suspend fun readQuietly(asked: Int, source: SubsonicSource, playlist: Playlist) {
    try {
      // The stamp from the *listing*. If the playlist is edited between the two answers, the next
      // listing's stamp then differs from the stored one and the songs are read once more.
      read(asked, source, playlist.id) { playlist.changed }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      // Deleted in another client since it was listed, or the connection went. See [refresh].
    }
  }

  private suspend fun read(
    asked: Int,
    source: SubsonicSource,
    playlistId: String,
    stamp: (Playlist) -> String?,
  ) {
    val fetched = try {
      source.getPlaylist(playlistId, UNSTAMPED)
    } catch (e: SubsonicErrorException) {
      if (e.code == NOT_FOUND) store(asked) { dao.remove(playlistId) }
      throw e
    }
    store(asked) {
      dao.storeSongs(
        PlaylistMapper.withSongsRead(fetched.playlist, stamp(fetched.playlist)),
        PlaylistMapper.songs(fetched.playlist.id, fetched.songs),
      )
    }
  }

  private suspend fun currentAccount(): Int = writing.withLock { account }

  private suspend fun store(asked: Int, write: suspend () -> Unit) = writing.withLock {
    if (asked == account) write()
  }

  private companion object {
    /** Enough to hide the round trips, few enough that a small server does not notice. */
    const val PARALLEL_READS = 4

    /** Subsonic's "the requested data was not found". */
    const val NOT_FOUND = 70

    /**
     * The `musicFolderId` sent with every read, and never looked at: `getPlaylist` only stamps it
     * on the songs it returns, and which library a song is in is the mirror's answer.
     */
    const val UNSTAMPED = 0
  }
}
