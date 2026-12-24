package io.github.helios57.nitrosonic.model

/**
 * One place in a book the listener wanted to find again.
 *
 * The place is a **file and a position inside it**, the same grain `media_progress` uses, and not a
 * position in the whole book: a book's length on the server changes when a file is replaced or
 * re-tagged, and every bookmark behind the change would then point somewhere else.
 *
 * [note] is empty rather than null when nothing was typed. There is one way to say "no note".
 */
data class Bookmark(
  val id: Long,
  val bookId: String,
  val mediaId: String,
  val positionMs: Long,
  val note: String,
  val createdAtEpochMs: Long,
)
