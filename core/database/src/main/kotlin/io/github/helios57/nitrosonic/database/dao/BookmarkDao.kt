package io.github.helios57.nitrosonic.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.github.helios57.nitrosonic.database.entity.BookmarkEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface BookmarkDao {

  /** `REPLACE` so that undoing a delete can put the row back under the id it had. */
  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insert(bookmark: BookmarkEntity): Long

  @Query("SELECT * FROM bookmarks")
  suspend fun findAll(): List<BookmarkEntity>

  @Query("DELETE FROM bookmarks WHERE id = :id")
  suspend fun delete(id: Long)

  /** Oldest first. The place in the *book* needs the file order, which the caller has. */
  @Query("SELECT * FROM bookmarks WHERE bookId = :bookId ORDER BY createdAtEpochMs, id")
  fun observe(bookId: String): Flow<List<BookmarkEntity>>
}
