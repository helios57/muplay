package io.github.helios57.nitrosonic.book

import io.github.helios57.nitrosonic.media.BookChapter
import io.github.helios57.nitrosonic.media.BookTimeline
import io.github.helios57.nitrosonic.model.Bookmark

/** One bookmark as the list draws it. */
data class BookmarkRow(
  val bookmark: Bookmark,
  /** The listener's own words, or the chapter's name when there are none. */
  val title: String,
  /** Where it is, as a clock a listener can compare with the player's. */
  val place: String,
  /** False when the server no longer has the file. The row stays, because the note may matter. */
  val isInBook: Boolean,
)

/**
 * The bookmarks in the order the book is read, which is not the order they were made.
 *
 * Without a [timeline] -- the chapters are still being read, or could not be -- the order between
 * two files is not known, so they stay as they came: oldest first.
 */
internal fun bookmarkRows(bookmarks: List<Bookmark>, timeline: List<BookChapter>): List<BookmarkRow> {
  if (timeline.isEmpty()) {
    return bookmarks.map { BookmarkRow(it, titleOf(it, null), formatClock(it.positionMs), isInBook = true) }
  }
  return bookmarks
    .map { it to BookTimeline.chapterAt(timeline, it.mediaId, it.positionMs) }
    .sortedBy { (bookmark, chapter) ->
      if (chapter == null) Long.MAX_VALUE else bookPositionOf(bookmark, timeline)
    }
    .map { (bookmark, chapter) ->
      BookmarkRow(
        bookmark = bookmark,
        title = titleOf(bookmark, chapter),
        place = if (chapter == null) BOOKMARK_FILE_GONE_LABEL else formatClock(bookPositionOf(bookmark, timeline)),
        isInBook = chapter != null,
      )
    }
}

/** What the "add a bookmark" dialog says it is about to mark. */
internal fun bookmarkPlace(draft: BookmarkDraft, timeline: List<BookChapter>): String {
  val clock = formatClock(BookTimeline.bookPositionMs(timeline, draft.mediaId, draft.positionMs))
  val chapter = BookTimeline.chapterAt(timeline, draft.mediaId, draft.positionMs) ?: return clock
  return "${chapter.title}, $clock"
}

private fun bookPositionOf(bookmark: Bookmark, timeline: List<BookChapter>): Long =
  BookTimeline.bookPositionMs(timeline, bookmark.mediaId, bookmark.positionMs)

private fun titleOf(bookmark: Bookmark, chapter: BookChapter?): String = when {
  bookmark.note.isNotEmpty() -> bookmark.note
  chapter != null -> chapter.title
  else -> UNTITLED_BOOKMARK_LABEL
}
