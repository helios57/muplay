package io.github.helios57.nitrosonic.book

import io.github.helios57.nitrosonic.database.BookmarkStore
import io.github.helios57.nitrosonic.model.Bookmark
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/** A place that has been marked and not yet saved: the note is still being typed. */
data class BookmarkDraft(val bookId: String, val mediaId: String, val positionMs: Long)

/**
 * One book's bookmarks as a view model holds them. [deleted] is the last one deleted here, kept so
 * that it can be put back.
 */
data class BookmarkEdits(
  val bookmarks: List<Bookmark> = emptyList(),
  val deleted: Bookmark? = null,
  val draft: BookmarkDraft? = null,
)

/** What the book screen and the player both do with bookmarks, so that they do it the same way. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class BookmarkEditor(
  private val store: BookmarkStore,
  private val scope: CoroutineScope,
) {
  private val bookId = MutableStateFlow<String?>(null)
  private val deleted = MutableStateFlow<Bookmark?>(null)
  private val draft = MutableStateFlow<BookmarkDraft?>(null)

  val edits: Flow<BookmarkEdits> = combine(
    bookId.flatMapLatest { id -> if (id == null) flowOf(emptyList()) else store.observe(id) },
    deleted,
    draft,
    ::BookmarkEdits,
  )

  /**
   * Follows [id]. An undo offered for one book must not sit on the screen of the next, and neither
   * may a note still being typed.
   */
  fun show(id: String?) {
    if (bookId.value == id) return
    deleted.value = null
    draft.value = null
    bookId.value = id
  }

  fun begin(place: BookmarkDraft) {
    draft.value = place
  }

  fun discard() {
    draft.value = null
  }

  fun save(note: String) {
    val place = draft.value ?: return
    draft.value = null
    scope.launch { store.add(place.bookId, place.mediaId, place.positionMs, note) }
  }

  fun delete(bookmark: Bookmark) {
    deleted.value = bookmark
    scope.launch { store.delete(bookmark.id) }
  }

  fun undoDelete() {
    val bookmark = deleted.value ?: return
    deleted.value = null
    scope.launch { store.restore(bookmark) }
  }
}
