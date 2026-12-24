package io.github.helios57.nitrosonic.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import io.github.helios57.nitrosonic.database.entity.SongEntity
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test

class BookmarkRepositoryTest {

  private lateinit var db: NitrosonicDatabase
  private lateinit var repository: BookmarkRepository
  private var nowMs = 1_000L

  private val clock = object : Clock() {
    override fun instant(): Instant = Instant.ofEpochMilli(nowMs)
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId?): Clock = this
  }

  @Before
  fun setUp() {
    db = Room.inMemoryDatabaseBuilder(
      ApplicationProvider.getApplicationContext(),
      NitrosonicDatabase::class.java,
    ).build()
    repository = BookmarkRepository(db.bookmarkDao(), clock)
  }

  @After
  fun tearDown() {
    if (::db.isInitialized) db.close()
  }

  @Test
  fun aBookmarkIsListedUnderItsOwnBookOldestFirst(): Unit = runBlocking {
    repository.add("book", "part-2", 5_000L, "the letter")
    nowMs = 2_000L
    repository.add("book", "part-1", 1_000L, "")
    repository.add("other", "file", 9_000L, "elsewhere")

    val marks = repository.observe("book").first()

    assertThat(marks.map { it.mediaId }).containsExactly("part-2", "part-1")
    assertThat(marks.first().positionMs).isEqualTo(5_000L)
    assertThat(marks.first().note).isEqualTo("the letter")
    assertThat(marks.first().createdAtEpochMs).isEqualTo(1_000L)
  }

  @Test
  fun deletingTakesOneAndUndoPutsItBackWhereItWas(): Unit = runBlocking {
    repository.add("book", "part-1", 1_000L, "first")
    nowMs = 2_000L
    repository.add("book", "part-1", 2_000L, "second")

    repository.observe("book").test {
      val before = awaitItem()
      repository.delete(before.first().id)
      assertThat(awaitItem().map { it.note }).containsExactly("second")

      repository.restore(before.first())
      // The same row, not a new one at the end of the list.
      assertThat(awaitItem()).isEqualTo(before)
      cancelAndIgnoreRemainingEvents()
    }
  }

  @Test
  fun aLibraryResyncKeepsTheBookmarks(): Unit = runBlocking {
    val song = SongEntity(
      id = "part-1", libraryId = 2, albumId = "book", artistId = null, title = "Part One",
      albumName = "Book", artistName = "Author", trackNumber = 1, discNumber = 1,
      durationSeconds = 5, suffix = "mp3", coverArtId = null, sortTitle = "part one",
    )
    db.browseDao().replaceLibraryContents(2, emptyList(), emptyList(), listOf(song))
    repository.add("book", "part-1", 1_000L, "kept")

    // The book goes missing for one scan and comes back, as it does when a disk is remounted.
    db.browseDao().replaceLibraryContents(2, emptyList(), emptyList(), emptyList())
    db.browseDao().replaceLibraryContents(2, emptyList(), emptyList(), listOf(song))

    assertThat(repository.observe("book").first().map { it.note }).containsExactly("kept")
  }
}
