package io.github.helios57.nitrosonic.database

import io.github.helios57.nitrosonic.database.dao.BookmarkDao
import io.github.helios57.nitrosonic.database.entity.BookmarkEntity
import io.github.helios57.nitrosonic.model.Bookmark
import java.time.Clock
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** What a screen needs of the bookmarks. [BookmarkRepository] is the one that ships. */
interface BookmarkStore {

  fun observe(bookId: String): Flow<List<Bookmark>>

  suspend fun add(bookId: String, mediaId: String, positionMs: Long, note: String)

  suspend fun delete(id: Long)

  /** Undo of [delete]: the same row, id and creation time included. */
  suspend fun restore(bookmark: Bookmark)
}

/**
 * The listener's bookmarks, on this phone only: Subsonic has a bookmark call, but it keeps one per
 * file and replaces it on every save, which is a resume position and not a list of marked places.
 *
 * Lives and dies exactly as `media_progress` does. A sync never touches the table, and signing out
 * keeps it: the confirmation there says that audiobook positions stay on this phone, and a bookmark
 * is one. See [AccountReset].
 */
class BookmarkRepository @Inject constructor(
  private val bookmarkDao: BookmarkDao,
  private val clock: Clock,
) : BookmarkStore {

  override fun observe(bookId: String): Flow<List<Bookmark>> =
    bookmarkDao.observe(bookId).map { rows -> rows.map(::toModel) }

  override suspend fun add(bookId: String, mediaId: String, positionMs: Long, note: String) {
    bookmarkDao.insert(
      BookmarkEntity(
        bookId = bookId,
        mediaId = mediaId,
        // A player with no timeline reports a negative position.
        positionMs = positionMs.coerceAtLeast(0L),
        note = note.trim(),
        createdAtEpochMs = clock.millis(),
      ),
    )
  }

  override suspend fun delete(id: Long) = bookmarkDao.delete(id)

  override suspend fun restore(bookmark: Bookmark) {
    bookmarkDao.insert(
      BookmarkEntity(
        id = bookmark.id,
        bookId = bookmark.bookId,
        mediaId = bookmark.mediaId,
        positionMs = bookmark.positionMs,
        note = bookmark.note,
        createdAtEpochMs = bookmark.createdAtEpochMs,
      ),
    )
  }

  private fun toModel(row: BookmarkEntity) =
    Bookmark(row.id, row.bookId, row.mediaId, row.positionMs, row.note, row.createdAtEpochMs)
}
