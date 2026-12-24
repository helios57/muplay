package io.github.helios57.nitrosonic.book

import io.github.helios57.nitrosonic.media.BookChapter

/**
 * A finger on the chapter's slider, and the chapter it went down on.
 *
 * The chapter is kept because the audio goes on under the finger. The next chapter can begin before
 * it lifts, and three quarters of the way through the old one is a different place from three
 * quarters of the way through the new one.
 */
internal data class ChapterDrag(
  val chapter: BookChapter?,
  val durationMs: Long,
  val fraction: Float,
) {
  val positionMs: Long get() = positionAt(fraction, durationMs)
}

/**
 * How far along a slider [positionMs] is. An unmeasured duration arrives as `0`, and `x / 0f` is
 * Infinity, which a slider draws as full on a chapter that has just begun.
 */
internal fun fractionOf(positionMs: Long, durationMs: Long): Float =
  if (durationMs <= 0L) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)

/** The other direction. In `Double`: a `Float` is seconds out on a book of thirty hours. */
internal fun positionAt(fraction: Float, durationMs: Long): Long =
  (fraction.toDouble() * durationMs).toLong()
