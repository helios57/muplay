package io.github.helios57.nitrosonic.media

import io.github.helios57.nitrosonic.model.Song
import java.io.File
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class QueueStoreTest {

  @TempDir lateinit var directory: Path

  private val file: File get() = directory.resolve("queue.json").toFile()

  private val songs = (1..3).map {
    Song(
      id = "s$it", libraryId = 1, title = "Song $it", albumId = null, albumName = null,
      artistId = null, artistName = null, trackNumber = null, discNumber = null,
      durationSeconds = 60, suffix = "mp3", coverArtId = null,
    )
  }
  private val queue = SavedQueue(songs, currentIndex = 0, positionMs = 0, repeatMode = 2, shuffle = false)

  @Test
  fun `a place is found again without the songs being written again`() = runTest {
    val store = QueueStore(file)
    store.save(queue)
    val written = file.readText()

    store.savePlace(currentIndex = 2, positionMs = 45_000)

    assertThat(file.readText()).isEqualTo(written)
    // Another store, as after a restart: nothing of this may live in memory only.
    assertThat(QueueStore(file).load()).isEqualTo(queue.copy(currentIndex = 2, positionMs = 45_000))
  }

  @Test
  fun `a new queue does not begin at the place in the one before it`() = runTest {
    val store = QueueStore(file)
    store.save(queue)
    store.savePlace(currentIndex = 2, positionMs = 45_000)

    store.saveBlocking(queue.copy(currentIndex = 1, positionMs = 7_000))

    assertThat(QueueStore(file).load()).isEqualTo(queue.copy(currentIndex = 1, positionMs = 7_000))
  }

  @Test
  fun `nothing is written about a queue that was forgotten`() = runTest {
    val store = QueueStore(file)
    store.save(queue)
    store.savePlace(currentIndex = 1, positionMs = 9_000)

    store.clear()
    store.savePlace(currentIndex = 2, positionMs = 45_000)

    assertThat(directory.toFile().list()).isEmpty()
    assertThat(store.load()).isNull()
  }

  @Test
  fun `a queue that cannot be written is said to be missing and leaves the one before`() = runTest {
    val store = QueueStore(file)
    assertThat(store.save(queue)).isTrue()
    // Where the next one is written first: a directory in its place is a write that fails.
    File(file.path + ".tmp").mkdirs()

    assertThat(store.save(queue.copy(currentIndex = 1))).isFalse()

    assertThat(QueueStore(file).load()).isEqualTo(queue)
  }
}
