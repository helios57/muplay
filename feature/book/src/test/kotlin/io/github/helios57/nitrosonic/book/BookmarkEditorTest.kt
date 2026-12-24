package io.github.helios57.nitrosonic.book

import io.github.helios57.nitrosonic.model.Bookmark
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** What the book screen and the player both do with bookmarks. */
class BookmarkEditorTest {

  private val store = FakeBookmarkStore()
  private val editor = BookmarkEditor(store, CoroutineScope(Dispatchers.Unconfined))

  private val first = Bookmark(1, "book", "p1", 1_000, "First", 0)
  private val other = Bookmark(2, "other", "p9", 1_000, "Elsewhere", 0)

  private fun edits(): BookmarkEdits = runBlocking { editor.edits.first() }

  @Test
  fun `the bookmarks are the shown book's, and none before a book is shown`() {
    store.rows.value = listOf(first, other)

    assertThat(edits().bookmarks).isEmpty()
    editor.show("book")
    assertThat(edits().bookmarks).containsExactly(first)
    editor.show("other")
    assertThat(edits().bookmarks).containsExactly(other)
  }

  @Test
  fun `a bookmark is stored where it was begun, with the note typed since`() {
    editor.show("book")
    editor.begin(BookmarkDraft("book", "p1", 5_000))
    assertThat(edits().draft).isEqualTo(BookmarkDraft("book", "p1", 5_000))

    editor.save("The letter")

    assertThat(store.calls).containsExactly("add(book, p1, 5000, The letter)")
    assertThat(edits().draft).isNull()
  }

  @Test
  fun `a second press of save stores nothing more`() {
    editor.show("book")
    editor.begin(BookmarkDraft("book", "p1", 5_000))
    editor.save("Once")
    editor.save("Once")

    assertThat(store.calls).containsExactly("add(book, p1, 5000, Once)")
  }

  @Test
  fun `a discarded bookmark is not stored`() {
    editor.show("book")
    editor.begin(BookmarkDraft("book", "p1", 5_000))
    editor.discard()
    editor.save("Too late")

    assertThat(edits().draft).isNull()
    assertThat(store.calls).isEmpty()
  }

  @Test
  fun `a deleted bookmark comes back as it was, once`() {
    store.rows.value = listOf(first)
    editor.show("book")

    editor.delete(first)
    assertThat(edits().bookmarks).isEmpty()
    assertThat(edits().deleted).isEqualTo(first)

    editor.undoDelete()
    editor.undoDelete()
    assertThat(edits().bookmarks).containsExactly(first)
    assertThat(edits().deleted).isNull()
    assertThat(store.calls).containsExactly("delete(1)", "restore(1)")
  }

  @Test
  fun `an undo and a half-typed note stay behind when another book is shown`() {
    store.rows.value = listOf(first, other)
    editor.show("book")
    editor.delete(first)
    editor.begin(BookmarkDraft("book", "p1", 5_000))

    editor.show("other")

    assertThat(edits().deleted).isNull()
    assertThat(edits().draft).isNull()
  }

  @Test
  fun `the next file of the same book leaves both alone`() {
    // The player calls `show` again at every file boundary.
    store.rows.value = listOf(first)
    editor.show("book")
    editor.delete(first)
    editor.begin(BookmarkDraft("book", "p1", 5_000))

    editor.show("book")

    assertThat(edits().deleted).isEqualTo(first)
    assertThat(edits().draft).isNotNull
  }
}
