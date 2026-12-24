package io.github.helios57.nitrosonic.book

import io.github.helios57.nitrosonic.model.BookSettings
import io.github.helios57.nitrosonic.model.BookSummary
import io.github.helios57.nitrosonic.model.ShelfSort

/** Which books the shelf shows. */
enum class ShelfFilter { ALL, IN_PROGRESS, NOT_STARTED, FINISHED }

/**
 * One row, with its words already made: the percentage and the time left are worked out once per
 * emission and not once per recomposition of every row.
 */
data class ShelfRow(
  val book: BookSummary,
  /** "45%", or null for a book that has not been started or is finished. */
  val percentLabel: String?,
  /** "3 h 12 m left" or "Finished", or null for a book that has not been started. */
  val remainingLabel: String?,
)

/** What the shelf shows. A sealed interface so the screen's `when` is exhaustive. */
sealed interface BookshelfUiState {

  /** The first query has not returned. */
  data object Loading : BookshelfUiState

  /** It has, and this library holds no audiobooks. */
  data object Empty : BookshelfUiState

  /**
   * The two groups are values and not getters over one list. They were getters, and every read of
   * one filtered the whole shelf again, on the main thread, each time a position was written.
   */
  data class Content(
    /** The top of the shelf: what the listener is part-way through. Always most recent first. */
    val continueListening: List<ShelfRow>,
    /** Everything else that [filter] lets through, in [sort] order. */
    val rest: List<ShelfRow>,
    /** What the fast-scroll index over [rest] is made of: titles, or authors when sorted by them. */
    val indexLabels: List<String>,
    val sort: ShelfSort,
    val filter: ShelfFilter,
    /** Sorting or filtering one book is not a choice. */
    val offersFilter: Boolean,
  ) : BookshelfUiState
}

/**
 * `null` is "the first query has not returned", which is a different fact from "there are no
 * audiobooks" -- collapsing them shows "you have no audiobooks" for the second before the shelf
 * loads, and that reads as a broken app rather than as a slow one.
 *
 * [books] arrives in `BookSummaries.order`, which is [ShelfSort.RECENT]: that order is used as it
 * comes and never worked out a second time here.
 */
internal fun bookshelfUiState(
  books: List<BookSummary>?,
  speeds: Map<String, Float>,
  sort: ShelfSort,
  filter: ShelfFilter,
): BookshelfUiState {
  if (books == null) return BookshelfUiState.Loading
  if (books.isEmpty()) return BookshelfUiState.Empty

  // Only the whole shelf has a top group. Under a filter, "Continue listening" over one half of
  // what the filter let through would be a heading for nothing the listener asked about.
  val shown = books.filter { filter.includes(it) }
  val (current, others) =
    if (filter == ShelfFilter.ALL) shown.partition { it.isInProgress } else emptyList<BookSummary>() to shown
  val sorted = others.inOrder(sort)
  return BookshelfUiState.Content(
    continueListening = current.map { shelfRow(it, speeds) },
    rest = sorted.map { shelfRow(it, speeds) },
    indexLabels = sorted.map { if (sort == ShelfSort.AUTHOR) it.author else it.title },
    sort = sort,
    filter = filter,
    offersFilter = books.size > 1,
  )
}

/**
 * `&& !isFinished`, not `hasStarted` alone. A finished book keeps its position, so on position
 * alone the shelf goes on offering to resume a book the listener has heard to the end.
 */
private val BookSummary.isInProgress: Boolean get() = hasStarted && !isFinished

private fun ShelfFilter.includes(book: BookSummary): Boolean = when (this) {
  ShelfFilter.ALL -> true
  ShelfFilter.IN_PROGRESS -> book.isInProgress
  // A book marked finished by hand has no position either, and it is not "not started".
  ShelfFilter.NOT_STARTED -> !book.hasStarted && !book.isFinished
  ShelfFilter.FINISHED -> book.isFinished
}

/** The last keys make each order total, so that no two reads of one shelf can differ. */
private fun List<BookSummary>.inOrder(sort: ShelfSort): List<BookSummary> = when (sort) {
  ShelfSort.RECENT -> this
  ShelfSort.TITLE -> sortedWith(compareBy({ it.title.lowercase() }, { it.bookId }))
  ShelfSort.AUTHOR ->
    sortedWith(compareBy({ it.author.lowercase() }, { it.title.lowercase() }, { it.bookId }))
}

private fun shelfRow(book: BookSummary, speeds: Map<String, Float>): ShelfRow = when {
  book.isFinished -> ShelfRow(book, percentLabel = null, remainingLabel = FINISHED_LABEL)
  book.hasStarted -> ShelfRow(
    book = book,
    percentLabel = percentLabel(book.progressFraction),
    remainingLabel = formatRemaining(
      listeningMs(book.remainingMs, speeds[book.bookId] ?: BookSettings.DEFAULT_SPEED),
    ),
  )
  else -> ShelfRow(book, percentLabel = null, remainingLabel = null)
}
