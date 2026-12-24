package io.github.helios57.nitrosonic.book

import io.github.helios57.nitrosonic.database.AudiobookRepository
import io.github.helios57.nitrosonic.media.AudiobookSnapshot
import io.github.helios57.nitrosonic.media.PlaybackConnection
import io.github.helios57.nitrosonic.media.PlaybackLauncher
import io.github.helios57.nitrosonic.media.ProgressGate
import io.github.helios57.nitrosonic.model.ResumePoint
import io.github.helios57.nitrosonic.model.Song
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Which file a book starts on.
 *
 * Task 6 moved this decision out of `ResumePolicy` deliberately: `resolve(mediaIds, requestedIndex)`
 * cannot tell "resume this book" from "play chapter 1 from the top", because both arrive as index
 * 0. The caller can, so the caller decides — and the policy still decides the *position*, which is
 * the guarantee the seam was built for.
 *
 * Out-of-range is folded to 0 rather than passed through: `indexOfFirst` returns -1 for a file a
 * server rescan removed, and -1 reaching `setMediaItems` is a crash rather than a fallback.
 * ([PlaybackLauncher] clamps as well, and that redundancy is deliberate — this function is the one
 * that is gated in Tier 1, and the clamp there is about a queue shrinking, not about a missing id.)
 */
internal fun startIndexFor(files: List<Song>, resumeAt: ResumePoint?): Int =
  files.indexOfFirst { it.id == resumeAt?.mediaId }.coerceAtLeast(0)

internal fun startIndexFor(files: List<Song>, mediaId: String): Int =
  files.indexOfFirst { it.id == mediaId }.coerceAtLeast(0)

/**
 * Where [mediaId] is in the queue, or -1.
 *
 * The item being played first: one file can be in a queue twice, and the first of the two would
 * send a seek inside this file to another place in the queue.
 */
internal fun queueIndexOf(queue: List<String>, currentIndex: Int, mediaId: String): Int =
  if (queue.getOrNull(currentIndex) == mediaId) currentIndex else queue.indexOf(mediaId)

/**
 * What a listener can ask a book to do.
 *
 * Playing is a *start index* and nothing else. The position is not this class's to choose and
 * cannot be: `NitroPlayer`'s seam discards the position argument of `setMediaItems` and asks
 * `ResumePolicy` instead. That is why "start from the beginning" below is expressed as **clearing
 * the progress** rather than as asking for zero — asking for zero would be answered with the
 * stored position, correctly.
 *
 * The policy reads memory, by design (Plan 3 forbids a Room read on the player's application
 * thread), and `QueueRepository` refreshes that memory before any queue with a book in it is set,
 * so nothing here has to.
 *
 * ### Why this delegates to [PlaybackLauncher] rather than driving a controller itself
 *
 * The plan's listing for this class injected `QueueRepository` and `PlaybackConnection` and
 * repeated `setMediaItems`/`prepare`/`play` here. That is a second copy of the sequence
 * [PlaybackLauncher] exists to be the only copy of, and the copy was already missing two things
 * that class documents at length: the `Handler(Looper.getMainLooper())` dispatcher every
 * `MediaController` call has to be made on, and the `TranscodeSeekSupport` negotiation that decides
 * whether seeking inside a transcoded stream works at all. Seeking is most of what an audiobook
 * player does, so silently dropping that negotiation for books specifically would have been the
 * worst possible place to drop it. What is genuinely this class's own is the *index*, and that is
 * all that is left here.
 */
@Singleton
class BookPlaybackLauncher @Inject constructor(
  private val audiobookRepository: AudiobookRepository,
  private val playbackLauncher: PlaybackLauncher,
  private val playbackConnection: PlaybackConnection,
  private val audiobookSnapshot: AudiobookSnapshot,
  private val progressGate: ProgressGate,
) {

  /** "Carry on" — the file the listener was last in. */
  suspend fun resume(bookId: String) {
    val files = audiobookRepository.files(bookId)
    playbackLauncher.play(files, startIndexFor(files, audiobookRepository.resumePoint(bookId)))
  }

  /** "Play *this* part" — the file the listener named, wherever the stored position is. */
  suspend fun playFile(bookId: String, mediaId: String) {
    val files = audiobookRepository.files(bookId)
    playbackLauncher.play(files, startIndexFor(files, mediaId))
  }

  /**
   * A point in a file of the book, found in the queue by the file.
   *
   * By its index in the book it was wrong whenever the queue was not exactly the book: with a track
   * queued in front, "next chapter" landed one file early. A file that is not in the queue any more
   * is played from there, as part of its book.
   */
  suspend fun seekTo(mediaId: String, positionMs: Long) {
    if (seekInQueue(mediaId, positionMs)) return
    val bookId = audiobookSnapshot.itemFor(mediaId)?.bookId ?: return
    playFile(bookId, mediaId)
    seekInQueue(mediaId, positionMs)
  }

  private suspend fun seekInQueue(mediaId: String, positionMs: Long): Boolean =
    playbackConnection.onController { controller ->
      val queue = List(controller.mediaItemCount) { controller.getMediaItemAt(it).mediaId }
      val index = queueIndexOf(queue, controller.currentMediaItemIndex, mediaId)
      if (index >= 0) controller.seekTo(index, positionMs)
      index >= 0
    }

  /**
   * "Start again."
   *
   * Expressed by **clearing the book's progress**, not by asking for position 0 — the seam would
   * resolve the stored position straight back. Clearing first is what makes the policy answer zero.
   * It is also the more honest state: there is no position, rather than a position that happens to
   * be zero beside a `lastPlayedAt` claiming otherwise.
   *
   * No empty-list guard: `PlaybackLauncher.launchQueue` already answers `null` for an empty queue
   * rather than throwing, and that is gated by `PlaybackLauncherTest`. A second guard here would
   * be an untested branch duplicating a tested one.
   */
  suspend fun restart(bookId: String) {
    decide(bookId) { audiobookRepository.restart(bookId) }
    playbackLauncher.play(audiobookRepository.files(bookId), 0)
  }

  /** The player keeps its place, so that a tap on the wrong button costs nothing. */
  suspend fun markFinished(bookId: String) {
    decide(bookId) { audiobookRepository.markFinished(bookId) }
  }

  suspend fun markUnfinished(bookId: String) {
    decide(bookId) { audiobookRepository.markUnfinished(bookId) }
  }

  /**
   * "I have not started this book." [restart] without the playing: a loaded player is taken back to
   * the beginning too, or the next press of play would carry on from the place just forgotten.
   */
  suspend fun markNotStarted(bookId: String) {
    val loaded = decide(bookId) { audiobookRepository.restart(bookId) }
    if (!loaded) return
    audiobookRepository.files(bookId).firstOrNull()?.let { seekInQueue(it.id, 0L) }
  }

  /**
   * Makes [change], and keeps the player from writing over it: see [ProgressGate].
   *
   * A book that is playing is paused first. "Finished" on a book that goes on talking is undone by
   * its very next sentence, and that is what used to happen.
   *
   * @return whether the player has this book loaded.
   */
  private suspend fun decide(bookId: String, change: suspend () -> Unit): Boolean {
    val files = audiobookRepository.fileIds(bookId)
    val loaded = playbackConnection.state.value.mediaId in files
    if (loaded) playbackConnection.onController { it.pause() }
    progressGate.holding(files, change)
    audiobookSnapshot.refresh()
    return loaded
  }
}
