package io.github.helios57.nitrosonic.book

import io.github.helios57.nitrosonic.media.BookChapter
import io.github.helios57.nitrosonic.model.Bookmark
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The bookmarks as the lists draw them. Three files, because on a single-file book a position in
 * the file and a position in the book are the same number.
 */
class BookmarkRowsTest {

  private val timeline = listOf(
    BookChapter(0, "One", "p1", 0, 0, 60_000, 0),
    BookChapter(1, "Two", "p2", 1, 0, 30_000, 60_000),
    BookChapter(2, "Three", "p2", 1, 30_000, 90_000, 90_000),
  )

  private fun bookmark(id: Long, mediaId: String, positionMs: Long, note: String = "") =
    Bookmark(id, "book", mediaId, positionMs, note, createdAtEpochMs = id)

  @Test
  fun `the rows are in the order the book is read, not the order they were made`() {
    val rows = bookmarkRows(
      listOf(bookmark(1, "p2", 45_000), bookmark(2, "p1", 50_000), bookmark(3, "p2", 5_000)),
      timeline,
    )

    // By position in the file alone it would be 3, 1, 2.
    assertThat(rows.map { it.bookmark.id }).containsExactly(2L, 3L, 1L)
  }

  @Test
  fun `a row is the listener's note, or the name of the chapter it is in`() {
    val rows = bookmarkRows(
      listOf(bookmark(1, "p2", 5_000, note = "The letter"), bookmark(2, "p2", 45_000)),
      timeline,
    )

    assertThat(rows.map { it.title }).containsExactly("The letter", "Three")
  }

  @Test
  fun `the time on a row is the one the whole-book clock shows there`() {
    assertThat(bookmarkRows(listOf(bookmark(1, "p2", 45_000)), timeline).single().place)
      .isEqualTo("1:45")
  }

  @Test
  fun `a bookmark in a file the server no longer has stays, last, and says so`() {
    val rows = bookmarkRows(
      listOf(bookmark(1, "deleted", 1_000, note = "Kept"), bookmark(2, "p2", 45_000)),
      timeline,
    )

    assertThat(rows.map { it.bookmark.id }).containsExactly(2L, 1L)
    assertThat(rows.map { it.isInBook }).containsExactly(true, false)
    assertThat(rows.last().title).isEqualTo("Kept")
    assertThat(rows.last().place).isEqualTo(BOOKMARK_FILE_GONE_LABEL)
  }

  @Test
  fun `a bookmark with no note in a file that is gone still has a name`() {
    assertThat(bookmarkRows(listOf(bookmark(1, "deleted", 1_000)), timeline).single().title)
      .isEqualTo(UNTITLED_BOOKMARK_LABEL)
  }

  @Test
  fun `before the chapters are read every bookmark is there and none is said to be gone`() {
    val rows = bookmarkRows(listOf(bookmark(1, "p2", 45_000), bookmark(2, "p1", 5_000)), emptyList())

    assertThat(rows.map { it.bookmark.id }).containsExactly(1L, 2L)
    assertThat(rows.map { it.isInBook }).containsExactly(true, true)
    assertThat(rows.map { it.title }).containsOnly(UNTITLED_BOOKMARK_LABEL)
    assertThat(rows.map { it.place }).containsExactly("0:45", "0:05")
  }

  @Test
  fun `the dialog names the chapter and the time that are about to be marked`() {
    assertThat(bookmarkPlace(BookmarkDraft("book", "p2", 45_000), timeline)).isEqualTo("Three, 1:45")
    assertThat(bookmarkPlace(BookmarkDraft("book", "p2", 45_000), emptyList())).isEqualTo("0:45")
  }
}
