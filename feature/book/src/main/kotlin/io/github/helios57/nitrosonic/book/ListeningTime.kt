package io.github.helios57.nitrosonic.book

import io.github.helios57.nitrosonic.model.BookSettings

/**
 * How long [contentMs] of a book takes to hear at [speed].
 *
 * Every "left" in this feature goes through here. A listener reads "3 h left" as three hours of
 * their evening, and at 1.5x it is two. Positions and lengths stay in book time: those name a place
 * in the book, which no speed moves.
 */
internal fun listeningMs(contentMs: Long, speed: Float): Long =
  (contentMs / BookSettings.clampSpeed(speed).toDouble()).toLong()
