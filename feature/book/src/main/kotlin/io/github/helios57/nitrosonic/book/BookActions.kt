package io.github.helios57.nitrosonic.book

/** The book screen's main button, by where the listener is in the book. */
internal enum class BookPrimary(val label: String) {
  /** Never opened: there is nothing to resume, so the button says what it does. */
  Play(PLAY_BOOK_LABEL),
  Resume(RESUME_LABEL),
  /** Finished: `Resume` would replay the last seconds of the last file. This starts over. */
  ListenAgain(LISTEN_AGAIN_LABEL),
}

/**
 * What the book screen's menu can hold. [effect] is the line under the name, and it is about the
 * listener's place in the book: that is what these four differ in, and what a wrong tap costs.
 */
internal enum class BookMenuItem(val label: String, val effect: String) {
  StartOver(START_OVER_LABEL, "Plays from the start and forgets your place."),
  MarkFinished(MARK_FINISHED_LABEL, "Your place is kept."),
  NotFinishedYet(NOT_FINISHED_YET_LABEL, "Goes back to where you stopped."),
  MarkNotStarted(MARK_NOT_STARTED_LABEL, "As if you had never opened it."),
}

/**
 * What the book screen offers: one main button, and the rest in a menu.
 *
 * [losesPlace] is whether there is a place to lose. Everything that forgets it asks first then, and
 * does not when there is nothing to forget.
 */
internal data class BookActions(
  val primary: BookPrimary,
  val menu: List<BookMenuItem>,
  val losesPlace: Boolean,
)

/** [keepsPlace] is `BookSummary.keepsPlace`: finished by hand, with a place to go back to. */
internal fun bookActions(hasStarted: Boolean, isFinished: Boolean, keepsPlace: Boolean): BookActions = when {
  // Heard to its end, a book has no place to go back to, so "Not finished yet" is not offered.
  isFinished -> BookActions(
    primary = BookPrimary.ListenAgain,
    menu = listOfNotNull(BookMenuItem.NotFinishedYet.takeIf { keepsPlace }, BookMenuItem.MarkNotStarted),
    losesPlace = keepsPlace,
  )
  hasStarted -> BookActions(
    primary = BookPrimary.Resume,
    menu = listOf(BookMenuItem.StartOver, BookMenuItem.MarkFinished, BookMenuItem.MarkNotStarted),
    losesPlace = true,
  )
  else -> BookActions(BookPrimary.Play, listOf(BookMenuItem.MarkFinished), losesPlace = false)
}

internal fun BookUiState.Content.actions(): BookActions =
  bookActions(book.hasStarted, book.isFinished, book.keepsPlace)

/** "Finished" on a finished book, rather than "under a minute left" -- which reads as a nag. */
internal fun remainingLabel(remainingMs: Long, isFinished: Boolean): String =
  if (isFinished) FINISHED_LABEL else formatRemaining(remainingMs)
