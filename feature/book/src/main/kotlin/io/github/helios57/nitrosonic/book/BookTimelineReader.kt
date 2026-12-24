package io.github.helios57.nitrosonic.book

import io.github.helios57.nitrosonic.database.AudiobookRepository
import io.github.helios57.nitrosonic.media.BookChapter
import io.github.helios57.nitrosonic.media.BookFile
import io.github.helios57.nitrosonic.media.BookTimeline
import io.github.helios57.nitrosonic.media.ChapterRepository
import io.github.helios57.nitrosonic.model.Song
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One book's chapters, in one place.
 *
 * **It exists to have exactly one copy of this composition.** Both `BookViewModel` and
 * `BookPlayerViewModel` need a `List<BookChapter>` for the same book, and the four lines that
 * build one -- read the files, ask the chapter repository, convert `durationSeconds` to
 * milliseconds, hand both to [BookTimeline.of] -- are the kind of hand-written pair this
 * repository has repeatedly watched drift. Two copies would drift on the seconds-to-milliseconds
 * conversion first, and the symptom would be one screen's chapter boundaries a thousand times off
 * the other's.
 *
 * **It is deliberately ungated, and the same admission `BookPlaybackLauncher` carries applies.**
 * `AudiobookRepository` is Room and `ChapterRepository` is an HTTP `MetadataRetriever`, so nothing
 * on the JVM tier can reach either, and this project bans mock frameworks. So this class measures
 * LINE 0 and `warnUngatedClasses` names it on every run, which is the honest signal; a floor of
 * `0.00` would not be. Everything it *decides* is already gated one layer down --
 * `BookTimeline.of` has its own floor in `:core:media` -- and everything above it is behind
 * `BookSource`/`BookPlayerControls`, which is where the fast tier picks it up again.
 */
@Singleton
class BookTimelineReader @Inject constructor(
  private val audiobookRepository: AudiobookRepository,
  private val chapterRepository: ChapterRepository,
) {

  suspend fun timeline(bookId: String): List<BookChapter> {
    val files = audiobookRepository.files(bookId)
    return BookTimeline.of(files.map(::bookFile), chapterRepository.chaptersFor(files))
  }

  /**
   * The files of a multi-file book as its chapters, from Room and with no request.
   *
   * What the player goes by until [timeline] answers, and all it has when that read fails. Without
   * it the third file of a book counted as the book from its first second: the clock, the time left
   * and the scrubber were all wrong by everything before it. Empty for a single file, whose only
   * "chapter" would be the whole book.
   */
  suspend fun fileChapters(bookId: String): List<BookChapter> {
    val files = audiobookRepository.files(bookId)
    return if (files.size > 1) BookTimeline.of(files.map(::bookFile), emptyMap()) else emptyList()
  }

  /**
   * The same read, for a listener who has pressed "Try again" under a failed one.
   *
   * [ChapterRepository.forgetFailures] first, and without it this method would be a lie:
   * a probe that threw is remembered in memory precisely so that reopening the book does not pay
   * the same timeout again, and [timeline] alone would be handed that remembered failure without a
   * packet leaving the device. Forgetting **every** remembered failure rather than this book's is
   * deliberate -- a person pressing retry is saying "the server is back", which is information
   * about the server and not about one book.
   */
  suspend fun reread(bookId: String): List<BookChapter> {
    chapterRepository.forgetFailures()
    return timeline(bookId)
  }

  private fun bookFile(song: Song) = BookFile(song.id, song.title, song.durationSeconds * 1_000L)
}
