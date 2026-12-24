package io.github.helios57.nitrosonic.database.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A listener's bookmark. See [io.github.helios57.nitrosonic.model.Bookmark] for why the place is a file
 * and a position in it.
 *
 * **No foreign key to `albums` or `songs`**, for the reason `media_progress` has none: a sync
 * replaces a library's rows wholesale, and a cascade would delete every bookmark on the first one.
 * So a bookmark outlives a resync, and a book that disappears from the server and comes back still
 * has its bookmarks.
 */
@Entity(tableName = "bookmarks", indices = [Index("bookId")])
data class BookmarkEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val bookId: String,
  val mediaId: String,
  val positionMs: Long,
  val note: String,
  val createdAtEpochMs: Long,
)
