package io.github.helios57.nitrosonic.media

import android.database.sqlite.SQLiteException
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheWriter
import io.github.helios57.nitrosonic.database.NotConfiguredException
import io.github.helios57.nitrosonic.database.OfflinePlaylist
import io.github.helios57.nitrosonic.database.OfflineRepository
import io.github.helios57.nitrosonic.database.OftenPlayedSettings
import io.github.helios57.nitrosonic.database.SongPlayRepository
import io.github.helios57.nitrosonic.database.SubsonicSourceProvider
import io.github.helios57.nitrosonic.media.di.OfflineAudioCache
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.PlaylistWithSongs
import io.github.helios57.nitrosonic.model.Song
import io.github.helios57.nitrosonic.model.StreamFormat
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the downloader is doing for the saved playlists. Per-playlist counts come from [OfflineDownloads.saved]. */
sealed interface DownloadActivity {
  data object Idle : DownloadActivity

  data class Downloading(val title: String) : DownloadActivity

  /** Stopped with songs left; [OfflineDownloads.resume] tries again. */
  data class Stalled(val cause: StallCause) : DownloadActivity
}

/** Why songs of a saved playlist are not here although nothing is fetching them. */
enum class StallCause {
  /** The server did not answer, or the answer broke off. */
  UNREACHABLE,

  /** It answered, and not with the song. */
  REFUSED,

  /** The phone could not write the song down, which in practice is a lack of space. */
  NOT_STORED,

  /** They were added on the server and nobody asked for them here, so they wait for Wi-Fi. */
  METERED,
}

/**
 * **Keeps the audio of saved playlists, and of the songs played often, on the phone.**
 *
 * One song at a time, in the background, into the [OfflineAudioCache] under the song's id -- the
 * same key playback reads, which is the whole mechanism: `NitrosonicDataSourceFactory.create` looks in
 * that cache first, so a downloaded song plays with no request. What should be there is
 * [OfflineRepository]'s and [SongPlayRepository]'s; this class makes the bytes match it, and a song
 * both want is there once and stays until neither does.
 *
 * Saved playlists come first and were asked for by name, so they use whatever connection there is.
 * One song the server will not give does not keep the others waiting, but a dead connection stops
 * the run at once rather than walking the rest of the list into it. Either way it says so
 * ([DownloadActivity.Stalled]); [resume] picks up where it stopped, and a half-written song
 * continues from its last byte because `CacheWriter` reads what is cached first.
 *
 * A saved playlist follows the one on the server ([followServer]). What that adds was not asked for
 * by name, and waits for a connection that is not metered.
 *
 * Often-played songs ([OftenPlayedPolicy]) follow, without a word. Most cost no download at all: a
 * song that was just played to its end is copied out of the streaming cache. The rest wait for a
 * connection that is not metered.
 */
@Singleton
@OptIn(UnstableApi::class)
class OfflineDownloads @Inject constructor(
  private val repository: OfflineRepository,
  private val sourceProvider: SubsonicSourceProvider,
  private val dataSources: NitrosonicDataSourceFactory,
  @OfflineAudioCache private val cache: Cache,
  private val plays: SongPlayRepository,
  private val oftenPlayed: OftenPlayedSettings,
  private val phone: PhoneConditions,
) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val activity = MutableStateFlow<DownloadActivity>(DownloadActivity.Idle)

  /** The run in progress. Not private so that a test can wait for the end of it. */
  internal var job: Job? = null
    private set
  private var again = false

  /**
   * Held to change which songs are wanted and to delete the ones that are not, so audio is never
   * deleted between one side letting go of it and the other asking for it.
   */
  private val wanted = Mutex()

  /** Songs whose last attempt failed: tried after the others, or one could block all. */
  private val failed = mutableSetOf<String>()

  @Volatile private var writing: Pair<String, CacheWriter>? = null

  val state: StateFlow<DownloadActivity> = activity.asStateFlow()

  fun saved(): Flow<List<OfflinePlaylist>> = repository.observe()

  /** Keeps [playlist] as [songs] and starts fetching whatever of it is not here yet. */
  suspend fun save(playlist: Playlist, songs: List<Song>) {
    wanted.withLock { deleteUnwanted(repository.save(playlist, songs)) }
    resume()
  }

  /** Forgets [playlistId] and deletes the audio nothing else needs. */
  suspend fun remove(playlistId: String) =
    wanted.withLock { deleteUnwanted(repository.remove(playlistId)) }

  /** The kept copy of [playlistId], downloaded songs only, or null when it is not kept. */
  suspend fun keptCopy(playlistId: String): PlaylistWithSongs? {
    val playlist = repository.playlist(playlistId) ?: return null
    val downloaded = repository.downloadedIds()
    return PlaylistWithSongs(playlist, repository.songs(playlistId).filter { it.id in downloaded })
  }

  /** One more play of [songId], unless the listener turned this off. The next [resume] acts on it. */
  fun recordPlay(songId: String): Job = scope.launch {
    try {
      if (oftenPlayed.enabled.first()) plays.recordPlay(songId)
    } catch (_: SQLiteException) {
      // A phone with no space left loses the count, not the song that is playing.
    }
  }

  /** Forgets how often anything was played, and deletes the audio that was kept because of it. */
  suspend fun clearOftenPlayed() = wanted.withLock {
    val kept = plays.keptIds()
    plays.clear()
    deleteUnwanted(kept)
  }

  /** Starts the downloader if it is not running. Safe to call as often as a screen opens. */
  @Synchronized
  fun resume() {
    again = true
    if (job?.isActive == true) return
    job = scope.launch { while (anotherRound()) drain() }
  }

  /** Under [resume]'s lock, so a call that arrives just as a run ends is not lost. */
  @Synchronized
  private fun anotherRound(): Boolean {
    if (!again) job = null
    return again.also { again = false }
  }

  /** Deletes every song's audio. Sign-out; the bookkeeping is cleared by its own entries. */
  suspend fun clearAudio() {
    val running = synchronized(this) { job }
    val unfinished = writing
    running?.cancel()
    unfinished?.second?.cancel()
    runInterruptible(Dispatchers.IO) { cache.keys.toList().forEach(cache::removeResource) }
    // A download that is cut off commits what it has when it closes, which can be after the line
    // above, and nothing would ever own those bytes again.
    if (unfinished != null) running?.invokeOnCompletion { cache.removeResource(unfinished.first) }
    activity.value = DownloadActivity.Idle
  }

  /**
   * What was added to a saved playlist on the server is fetched, and what was taken out of it is
   * let go. On an unmetered connection only: until then the copy that was asked for stays whole,
   * rather than half replaced, and nobody pays for songs they did not ask for on the way.
   */
  private suspend fun followServer() {
    if (!phone.isUnmetered()) return
    try {
      wanted.withLock { deleteUnwanted(repository.followServer()) }
    } catch (_: SQLiteException) {
      // No space left to write it down. The playlist stays as it was.
    }
  }

  private suspend fun drain() {
    followServer()
    fetchSaved()
    try {
      while (keepOneOftenPlayed()) {
        // A playlist saved in the meantime does not wait for the rest of these.
        if (activity.value == DownloadActivity.Idle) fetchSaved()
      }
    } catch (_: SQLiteException) {
      // Nobody asked for these by name, so a phone too full to write this down is not told here.
    }
  }

  private suspend fun fetchSaved() {
    val cause = fetchAllSaved()
    activity.value = if (cause == null) DownloadActivity.Idle else DownloadActivity.Stalled(cause)
  }

  /** Fetches the saved songs one after the other. Returns why some are left, or null when none is. */
  private suspend fun fetchAllSaved(): StallCause? {
    val refused = mutableSetOf<String>()
    var inARow = 0
    while (inARow < REFUSALS_IN_A_ROW) {
      val left = repository.pending()
      if (left.isEmpty()) return null
      val next = left.filter { it.songId !in refused && (it.asked || phone.isUnmetered()) }
        .minByOrNull { it.songId in failed }
        ?: return if (refused.isEmpty()) StallCause.METERED else StallCause.REFUSED
      activity.value = DownloadActivity.Downloading(next.title)
      try {
        fetch(next.songId, next.suffix)
        if (!repository.markDownloaded(next.songId)) delete(next.songId)
        failed -= next.songId
        inARow = 0
      } catch (e: IOException) {
        if (repository.pending().none { it.songId == next.songId }) {
          // Removed while it downloaded, and the cancel is what threw. The sink commits what it had
          // written when it closes, after `delete` ran, so delete again now the writer is done.
          delete(next.songId)
          continue
        }
        val cause = stallCauseOf(e)
        if (cause != StallCause.REFUSED) return cause
        failed += next.songId
        refused += next.songId
        inARow++
      } catch (_: SQLiteException) {
        return StallCause.NOT_STORED
      } catch (_: NotConfiguredException) {
        return null // Signing out: the credentials go first, and the saved playlists a moment later.
      }
    }
    return StallCause.REFUSED
  }

  private fun stallCauseOf(failure: IOException): StallCause = when (failure) {
    is HttpDataSource.InvalidResponseCodeException, is HttpDataSource.InvalidContentTypeException ->
      StallCause.REFUSED
    is CacheDataSink.CacheDataSinkException, is Cache.CacheException -> StallCause.NOT_STORED
    else -> StallCause.UNREACHABLE
  }

  /**
   * Lets go of what no longer earns its place, or else brings one more song here. False when there
   * is nothing more to do now. A failure is not shown, for the same reason: the next run tries again.
   */
  private suspend fun keepOneOftenPlayed(): Boolean {
    val plan = OftenPlayedPolicy.plan(plays.all(), phone.usableBytes())
    if (plan.drop.isNotEmpty()) {
      wanted.withLock {
        plan.drop.forEach { plays.stopKeeping(it) }
        deleteUnwanted(plan.drop)
      }
      return true
    }
    if (!oftenPlayed.enabled.first()) return false
    val next = plan.fetch.sortedBy { it in failed }.firstOrNull(::mayFetch) ?: return false
    val song = plays.song(next) ?: return false
    if (!wanted.withLock { plays.startKeeping(next) }) return true // Cleared since the plan was made.
    try {
      fetch(song.id, song.suffix)
      val size = checkNotNull(cache.wholeSizeOf(next)) { "the song ended early" }
      if (!plays.finishKeeping(next, size)) delete(next)
      failed -= next
      return true
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      failed += next
      delete(next) // Only if it was cleared meanwhile; otherwise the next run continues from here.
      return false
    }
  }

  /** Whether [songId] can be brought here without spending the listener's mobile data on it. */
  private fun mayFetch(songId: String): Boolean =
    cache.wholeSizeOf(songId) != null || dataSources.hasStreamed(songId) || phone.isUnmetered()

  private suspend fun fetch(songId: String, suffix: String?) {
    val format = StreamFormat.forSuffix(suffix, StreamFormat.DEFAULT_TRANSCODE_BITRATE_KBPS)
    val url = sourceProvider.current().streamUrl(songId, format)
    val spec = DataSpec.Builder().setUri(url.toUri()).setKey(songId).build()
    val writer = CacheWriter(dataSources.createDownload(), spec, null, null)
    writing = songId to writer
    try {
      runInterruptible(Dispatchers.IO) { writer.cache() }
    } finally {
      writing = null
    }
  }

  private suspend fun delete(songId: String) = wanted.withLock { deleteUnwanted(listOf(songId)) }

  /** With [wanted] held. Deletes those of [songIds] no saved playlist and no play count needs. */
  private suspend fun deleteUnwanted(songIds: Collection<String>) {
    if (songIds.isEmpty()) return
    val unwanted = songIds - repository.heldIds() - plays.keptIds()
    writing?.let { (id, writer) -> if (id in unwanted) writer.cancel() }
    runInterruptible(Dispatchers.IO) { unwanted.forEach(cache::removeResource) }
  }

  private companion object {
    /**
     * After this many the reason is not the songs. A changed password is refused song by song, and
     * a server that blocks an address after so many wrong ones would block this phone.
     */
    const val REFUSALS_IN_A_ROW = 3
  }
}
