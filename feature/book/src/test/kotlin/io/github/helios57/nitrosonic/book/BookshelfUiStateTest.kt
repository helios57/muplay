package io.github.helios57.nitrosonic.book

import io.github.helios57.nitrosonic.model.BookSummary
import io.github.helios57.nitrosonic.model.ShelfSort
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class BookshelfUiStateTest {

  private fun book(id: String, started: Boolean, finished: Boolean = false) = BookSummary(
    bookId = id, libraryId = 2, title = id, author = "$id Author", coverArtId = null, fileCount = 1,
    durationMs = 1_000, positionMs = if (started) 500 else 0, isFinished = finished,
    lastPlayedAtEpochMs = if (started) 1L else 0L,
  )

  private fun shelf(
    books: List<BookSummary>?,
    speeds: Map<String, Float> = emptyMap(),
    sort: ShelfSort = ShelfSort.RECENT,
    filter: ShelfFilter = ShelfFilter.ALL,
  ) = bookshelfUiState(books, speeds, sort, filter)

  private fun content(
    books: List<BookSummary>,
    speeds: Map<String, Float> = emptyMap(),
    sort: ShelfSort = ShelfSort.RECENT,
    filter: ShelfFilter = ShelfFilter.ALL,
  ) = shelf(books, speeds, sort, filter) as BookshelfUiState.Content

  private fun List<ShelfRow>.ids() = map { it.book.bookId }

  @Test
  fun `nothing loaded yet is loading, and no books is empty`() {
    // Three distinct states from three inputs. Collapsing "not loaded" and "none" shows a listener
    // "you have no audiobooks" for the second before the first query returns, which reads as a
    // broken app rather than as a slow one.
    assertThat(shelf(null)).isEqualTo(BookshelfUiState.Loading)
    assertThat(shelf(emptyList())).isEqualTo(BookshelfUiState.Empty)
    assertThat(shelf(listOf(book("a", started = false))))
      .isInstanceOf(BookshelfUiState.Content::class.java)
  }

  @Test
  fun `most recent first is the repository's order, preserved exactly`() {
    // That order is `BookSummaries.order`'s. A UI state that worked it out again would silently
    // undo it.
    val books = listOf(book("zed", started = false), book("alpha", started = false))

    assertThat(content(books).rest.ids()).containsExactly("zed", "alpha")
  }

  @Test
  fun `by title and by author, whatever the case, and the same way every time`() {
    val books = listOf(
      book("1", started = false).copy(title = "beta", author = "Zola"),
      book("3", started = false).copy(title = "Alpha", author = "adams"),
      book("2", started = false).copy(title = "Alpha", author = "adams"),
      book("4", started = false).copy(title = "Gamma", author = "Adams"),
    )

    assertThat(content(books, sort = ShelfSort.TITLE).rest.ids()).containsExactly("2", "3", "1", "4")
    assertThat(content(books, sort = ShelfSort.AUTHOR).rest.ids()).containsExactly("2", "3", "4", "1")
  }

  @Test
  fun `an order moves the shelf and never what is being listened to`() {
    val books = listOf(
      book("zed", started = true), book("alpha", started = true), book("beta", started = false),
    )

    assertThat(content(books, sort = ShelfSort.TITLE).continueListening.ids())
      .containsExactly("zed", "alpha")
  }

  @Test
  fun `the fast-scroll index is made of what the shelf is ordered by`() {
    val books = listOf(
      book("1", started = false).copy(title = "Beta", author = "Adams"),
      book("2", started = false).copy(title = "Alpha", author = "Zola"),
    )

    assertThat(content(books, sort = ShelfSort.TITLE).indexLabels).containsExactly("Alpha", "Beta")
    assertThat(content(books, sort = ShelfSort.AUTHOR).indexLabels).containsExactly("Adams", "Zola")
  }

  @Test
  fun `each filter shows its own books, in one list`() {
    val books = listOf(
      book("open", started = true),
      book("done", started = true, finished = true),
      // Marked finished by hand, so there is no position in it.
      book("ticked", started = false, finished = true),
      book("new", started = false),
    )

    val inProgress = content(books, filter = ShelfFilter.IN_PROGRESS)
    assertThat(inProgress.continueListening).isEmpty()
    assertThat(inProgress.rest.ids()).containsExactly("open")
    assertThat(content(books, filter = ShelfFilter.NOT_STARTED).rest.ids()).containsExactly("new")
    assertThat(content(books, filter = ShelfFilter.FINISHED).rest.ids())
      .containsExactly("done", "ticked")
  }

  @Test
  fun `a filter nothing passes is an empty list on a shelf with books, not an empty shelf`() {
    val content = content(
      listOf(book("a", started = false), book("b", started = false)),
      filter = ShelfFilter.FINISHED,
    )

    assertThat(content.rest).isEmpty()
    assertThat(content.filter).isEqualTo(ShelfFilter.FINISHED)
    assertThat(content.offersFilter).isTrue
  }

  @Test
  fun `one book is not offered a filter, and two are`() {
    assertThat(content(listOf(book("a", started = true))).offersFilter).isFalse
    assertThat(content(listOf(book("a", started = true), book("b", started = true))).offersFilter)
      .isTrue
  }

  @Test
  fun `a book in progress says how far and how long, at the speed it is heard at`() {
    val book = book("a", started = true).copy(durationMs = 10_800_000L, positionMs = 3_600_000L)

    val normal = content(listOf(book)).continueListening.single()
    assertThat(normal.percentLabel).isEqualTo("33%")
    assertThat(normal.remainingLabel).isEqualTo("2 h 0 m left")

    val double = content(listOf(book), speeds = mapOf("a" to 2f, "b" to 3f)).continueListening.single()
    assertThat(double.percentLabel).isEqualTo("33%")
    assertThat(double.remainingLabel).isEqualTo("1 h 0 m left")
  }

  @Test
  fun `a finished book says so, and one never opened says nothing`() {
    val content =
      content(listOf(book("done", started = true, finished = true), book("new", started = false)))

    assertThat(content.rest.map { it.remainingLabel }).containsExactly(FINISHED_LABEL, null)
    assertThat(content.rest.map { it.percentLabel }).containsExactly(null, null)
  }

  @Test
  fun `the continue-listening group is what has been started`() {
    val books = listOf(book("zed", started = true), book("alpha", started = false))

    val content = content(books)

    assertThat(content.continueListening.ids()).containsExactly("zed")
    assertThat(content.rest.ids()).containsExactly("alpha")
  }

  @Test
  fun `a book heard to the end leaves the continue-listening group without leaving the shelf`() {
    // The second half of `hasStarted && !isFinished`, and the only case that can tell that
    // conjunction from `hasStarted` alone: a finished book still has a position, so a shelf that
    // grouped on position keeps offering to resume a book the listener has finished. It stays on
    // the shelf -- deleting it from the shelf is a different, wrong answer.
    val books = listOf(book("done", started = true, finished = true), book("open", started = true))

    val content = content(books)

    assertThat(content.continueListening.ids()).containsExactly("open")
    assertThat(content.rest.ids()).containsExactly("done")
  }

  @Test
  fun `the two groups always partition the shelf`() {
    // One `partition`, so the pair cannot drop a book or show one twice -- which a hand-written
    // second predicate can, and which is invisible on a shelf of two.
    val books = listOf(
      book("zed", started = true),
      book("alpha", started = false),
      book("done", started = true, finished = true),
    )

    val content = content(books)

    assertThat((content.continueListening + content.rest).map { it.book })
      .containsExactlyInAnyOrderElementsOf(books)
  }
}
