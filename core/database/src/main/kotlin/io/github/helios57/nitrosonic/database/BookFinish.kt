package io.github.helios57.nitrosonic.database

import io.github.helios57.nitrosonic.database.entity.MediaProgressEntity
import io.github.helios57.nitrosonic.database.entity.SongEntity

/**
 * The one definition of "this book is finished", shared by the shelf ([BookSummaries]) and by the
 * playback side (`AudiobookSnapshot`), which have to agree or a finished book is resumed from a
 * place the shelf says it has already left.
 *
 * ### The rule, and the way it used to be wrong
 *
 * A book is finished when its **last file's** row says so *and no other file has been heard since*.
 * The first half is what `ProgressWriter` writes at `STATE_ENDED`; the second half is what makes
 * listening again possible. Before it, the flag lived on the last file's row for good, so a listener
 * who pressed Resume on a finished multi-file book restarted at part one, heard it for an hour, and
 * still found the book in the Finished group -- the flag on part three had nothing to tell it that
 * part one was newer.
 *
 * "Since" is compared on `lastPlayedAtEpochMs` with a **strict** `>`: `markFinished` stamps every
 * file with one `now`, and a tie must leave the book finished.
 */
object BookFinish {

  /**
   * [orderedIds] are the book's file ids in play order; [progress] is any map containing their
   * rows. An empty book is not finished.
   */
  fun isFinished(orderedIds: List<String>, progress: Map<String, MediaProgressEntity>): Boolean {
    val last = orderedIds.lastOrNull()?.let(progress::get) ?: return false
    if (!last.isFinished) return false
    return orderedIds.none { id ->
      val row = progress[id]
      row != null && row.lastPlayedAtEpochMs > last.lastPlayedAtEpochMs
    }
  }

  /**
   * Whether a finished book still has a place in it: it was marked finished by hand, part-way
   * through, and the mark can be taken back.
   *
   * [ordered] are the book's files in play order. A last file that stands at its end was heard to
   * the end. One at zero was never opened, so the place, if there is one, is in another file.
   */
  fun keepsPlace(ordered: List<SongEntity>, progress: Map<String, MediaProgressEntity>): Boolean {
    if (!isFinished(ordered.map { it.id }, progress)) return false
    val last = ordered.last()
    val positionMs = progress.getValue(last.id).positionMs
    if (positionMs > 0L) return !isAtEnd(positionMs, last)
    return ordered.any { file -> progress[file.id].let { it != null && it.positionMs > 0L } }
  }

  /** Whether [positionMs] is as good as the end of [file]. */
  fun isAtEnd(positionMs: Long, file: SongEntity): Boolean =
    positionMs >= file.durationSeconds * 1_000L - END_TOLERANCE_MS

  private const val END_TOLERANCE_MS = 1_000L
}
