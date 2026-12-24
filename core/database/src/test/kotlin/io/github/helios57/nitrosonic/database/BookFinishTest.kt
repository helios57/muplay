package io.github.helios57.nitrosonic.database

import io.github.helios57.nitrosonic.database.entity.MediaProgressEntity
import io.github.helios57.nitrosonic.database.entity.SongEntity
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class BookFinishTest {

  private fun row(id: String, finished: Boolean, at: Long) =
    id to MediaProgressEntity(id, 1_000L, finished, at, 1f, false, 0f)

  private val files = listOf("a", "b", "c")

  @Test
  fun `a book whose last file is finished is finished`() {
    assertThat(BookFinish.isFinished(files, mapOf(row("c", true, 10)))).isTrue
  }

  @Test
  fun `a finished file that is not the last one does not finish the book`() {
    assertThat(BookFinish.isFinished(files, mapOf(row("a", true, 10)))).isFalse
  }

  @Test
  fun `a last file that is not flagged does not finish the book`() {
    assertThat(BookFinish.isFinished(files, mapOf(row("c", false, 10)))).isFalse
  }

  @Test
  fun `hearing an earlier file after the ending un-finishes the book`() {
    // Resume on a finished book starts at part one. The flag on part three is stale from then on.
    val progress = mapOf(row("c", true, 10), row("a", false, 20))
    assertThat(BookFinish.isFinished(files, progress)).isFalse
  }

  @Test
  fun `an earlier file heard before the ending leaves the book finished`() {
    val progress = mapOf(row("a", false, 5), row("c", true, 10))
    assertThat(BookFinish.isFinished(files, progress)).isTrue
  }

  @Test
  fun `a tie in time leaves the book finished, because mark-finished stamps every file alike`() {
    val progress = mapOf(row("a", true, 10), row("b", true, 10), row("c", true, 10))
    assertThat(BookFinish.isFinished(files, progress)).isTrue
  }

  private fun file(id: String, seconds: Int) = SongEntity(
    id = id, libraryId = 2, albumId = "book", artistId = null, title = id, albumName = "book",
    artistName = "Author", trackNumber = null, discNumber = null, durationSeconds = seconds,
    suffix = "mp3", coverArtId = null, sortTitle = id,
  )

  private val songs = listOf(file("a", 100), file("b", 100), file("c", 100))

  private fun at(id: String, position: Long, finished: Boolean = false) =
    id to MediaProgressEntity(id, position, finished, 10, 1f, false, 0f)

  @Test
  fun `a book marked finished by hand keeps the place it was marked at`() {
    // In a file before the last one, which "mark as finished" gave a row it never had.
    assertThat(BookFinish.keepsPlace(songs, mapOf(at("b", 5_000), at("c", 0, finished = true)))).isTrue
    // In the last file itself.
    assertThat(BookFinish.keepsPlace(songs, mapOf(at("c", 5_000, finished = true)))).isTrue
  }

  @Test
  fun `a book heard to its end keeps no place, whatever its other files say`() {
    val progress = mapOf(at("a", 99_800), at("c", 99_200, finished = true))
    assertThat(BookFinish.keepsPlace(songs, progress)).isFalse
  }

  @Test
  fun `a book marked finished before it was opened has no place`() {
    assertThat(BookFinish.keepsPlace(songs, mapOf(at("c", 0, finished = true)))).isFalse
    assertThat(BookFinish.keepsPlace(songs, mapOf(at("a", 0), at("c", 0, finished = true)))).isFalse
  }

  @Test
  fun `a book that is not finished is not asked`() {
    assertThat(BookFinish.keepsPlace(songs, mapOf(at("b", 5_000)))).isFalse
    assertThat(BookFinish.keepsPlace(emptyList(), emptyMap())).isFalse
  }

  @Test
  fun `the last second of a file is its end`() {
    assertThat(BookFinish.isAtEnd(99_000, songs[0])).isTrue
    assertThat(BookFinish.isAtEnd(98_999, songs[0])).isFalse
  }

  @Test
  fun `a book with no files is not finished`() {
    assertThat(BookFinish.isFinished(emptyList(), mapOf(row("c", true, 10)))).isFalse
  }
}
