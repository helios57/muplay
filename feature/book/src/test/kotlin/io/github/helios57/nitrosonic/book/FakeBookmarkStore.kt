package io.github.helios57.nitrosonic.book

import io.github.helios57.nitrosonic.database.BookmarkStore
import io.github.helios57.nitrosonic.model.Bookmark
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** A [BookmarkStore] in memory, which records what it was asked for. */
internal class FakeBookmarkStore : BookmarkStore {
  val calls = mutableListOf<String>()
  val rows = MutableStateFlow<List<Bookmark>>(emptyList())

  override fun observe(bookId: String): Flow<List<Bookmark>> =
    rows.map { all -> all.filter { it.bookId == bookId } }

  override suspend fun add(bookId: String, mediaId: String, positionMs: Long, note: String) {
    calls += "add($bookId, $mediaId, $positionMs, $note)"
    rows.update { it + Bookmark(it.size + 1L, bookId, mediaId, positionMs, note, 0L) }
  }

  override suspend fun delete(id: Long) {
    calls += "delete($id)"
    rows.update { all -> all.filterNot { it.id == id } }
  }

  override suspend fun restore(bookmark: Bookmark) {
    calls += "restore(${bookmark.id})"
    rows.update { it + bookmark }
  }
}
