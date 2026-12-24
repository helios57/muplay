package io.github.helios57.nitrosonic.media

import androidx.media3.common.MediaItem
import io.github.helios57.nitrosonic.database.LibraryRepository
import io.github.helios57.nitrosonic.database.SubsonicSourceProvider
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.Song
import io.github.helios57.nitrosonic.model.StreamFormat
import io.github.helios57.nitrosonic.network.SubsonicSource
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Turns a [PlaybackQueue] of mirrored songs into the `MediaItem`s Media3 plays.
 *
 * The only entry point that builds a playable queue — per the constraints, repositories are the
 * only entry point to data and there is no domain layer, so the format decision and the URL
 * construction live here rather than in a use case or a ViewModel.
 *
 * One `SubsonicSource` for the whole queue, not one per song: `SubsonicSourceProvider.current()`
 * reads credentials, and doing that once per track in a hundred-track shuffle would be a hundred
 * DataStore reads for an answer that cannot change mid-call. The audiobook library set is read once
 * for the same reason, and is the only thing in this app that can answer "is this a book" -- see
 * [MediaItems] for why the protocol cannot.
 *
 * **`startIndex` is deliberately not consumed here.** `mediaItems` returns the *whole* queue,
 * whatever `PlaybackQueue.startIndex` names, because that index is an argument to
 * `Player.setMediaItems(items, startIndex, positionMs)`: dropping items here would hand Media3 a
 * truncated queue *and* an index into it. [PlaybackLauncher.play] is the one place the two are
 * joined, and `NitroPlaybackServiceTest.aQueueStartsPlayingAtTheTrackItsStartIndexNames` is the
 * assertion that they are -- on a device, because that is the only layer where it is observable.
 * Until that test existed nothing applied `startIndex` at all and every album started at track 1.
 */
@Singleton
class QueueRepository @Inject constructor(
  private val sourceProvider: SubsonicSourceProvider,
  private val libraryRepository: LibraryRepository,
  private val audiobookSnapshot: AudiobookSnapshot,
  private val transcodeSeek: TranscodeSeekSupport,
) {

  /** Never cancelled: this is a `@Singleton`, and an answer is worth having after the play it was for. */
  private val negotiations = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  /**
   * Every song this process has turned into a [MediaItem], by id. A `MediaItem` carries what a
   * player needs and not a whole [Song], so this is how `QueueStore` gets the queue back as songs
   * to write down. Every item any player holds was built here, so every one of them is in it.
   */
  private val built = java.util.concurrent.ConcurrentHashMap<String, Song>()

  /** The [Song] the item with this media id was built from, or null for one not built here. */
  fun songFor(mediaId: String): Song? = built[mediaId]

  /** Off the caller's thread, which is the main one: a folder can be a queue of thousands. */
  suspend fun mediaItems(queue: PlaybackQueue): List<MediaItem> = withContext(Dispatchers.Default) {
    queue.songs.forEach { built[it.id] = it }
    // Here for the reason the snapshot is refreshed here: every queue passes through. Only a tap in
    // this app used to ask, so a transcode started from a car, by voice or out of the saved queue
    // could not be seeked, nor be put back where it had been.
    //
    // Beside building the queue, and waited for only briefly. With the server out of reach the
    // question takes a connect timeout to fail, and songs that are on the phone need no answer. One
    // that comes later still counts, from the player's next event on.
    val negotiating = if (queue.songs.none { formatOf(it) is StreamFormat.Mp3 }) null
    else negotiations.launch { transcodeSeek.refreshIfUnknown() }
    val source = sourceProvider.current()
    // Once per queue, not once per song: the set cannot change mid-call, and a hundred-track
    // shuffle would otherwise be a hundred identical database reads.
    val audiobookLibraries = libraryRepository.idsWithRole(LibraryRole.AUDIOBOOKS).toSet()
    // Here, because every queue passes here and the resume policy reads the snapshot without
    // waiting. Only the book screen used to refresh it. A queue restored after a cold start, or one
    // started by voice or from a car, could be set before the snapshot had loaded: the policy then
    // knew no books, answered "from the start", and that zero was written over the listener's place.
    if (queue.songs.any { it.libraryId in audiobookLibraries }) audiobookSnapshot.refresh()
    val items = queue.songs.map { song -> mediaItem(source, song, song.libraryId in audiobookLibraries) }
    if (negotiating != null) withTimeoutOrNull(NEGOTIATION_WAIT_MS) { negotiating.join() }
    items
  }

  /** The queue a previous service left, with its current song going on from where it was. */
  suspend fun mediaItems(saved: SavedQueue): List<MediaItem> =
    mediaItems(PlaybackQueue.of(saved.songs, saved.currentIndex)).mapIndexed { index, item ->
      if (index == saved.currentIndex) MediaItems.resumingAt(item, saved.positionMs) else item
    }

  /**
   * Per song, not per queue: a library can hold both an Opus file and a FLAC, and deciding once for
   * the whole queue would send one of them the wrong way.
   */
  private fun formatOf(song: Song): StreamFormat =
    StreamFormat.forSuffix(song.suffix, StreamFormat.DEFAULT_TRANSCODE_BITRATE_KBPS)

  private fun mediaItem(source: SubsonicSource, song: Song, isAudiobook: Boolean): MediaItem {
    val format = formatOf(song)
    return MediaItems.of(
      song = song,
      streamUri = source.streamUrl(song.id, format),
      // The **id**, not a URL built from it. `source.coverArtUrl` appends the Subsonic `u`, `t` and
      // `s`, and everything on a `MediaItem` reaches the platform media session -- a surface any
      // notification listener reads. `ArtworkUrls` is where the credential goes back on, in this
      // process, for the three consumers that actually fetch bytes. See `MediaItems`.
      artworkId = song.coverArtId,
      isAudiobook = isAudiobook,
      // The same value the URL was built from, passed rather than recomputed: the served MIME
      // type and the `format` query parameter are two statements of one decision, and deciding
      // twice is how they drift.
      format = format,
    )
  }

  companion object {
    /**
     * The cover-art edge length requested for a notification and lock screen. Large enough for a
     * modern lock screen at 3x density, small enough that a hundred-item queue does not pull a
     * hundred full-resolution images through the notification's bitmap loader.
     */
    const val ARTWORK_SIZE_PX: Int = 512

    /** Far more than a server that is there needs, and short enough to still feel like a tap. */
    private const val NEGOTIATION_WAIT_MS = 1_500L
  }
}
