package io.github.helios57.nitrosonic.player

import io.github.helios57.nitrosonic.media.PlaybackState
import io.github.helios57.nitrosonic.media.QueueItem
import io.github.helios57.nitrosonic.media.QueueSnapshot
import io.github.helios57.nitrosonic.media.Repeat
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The queue screen's own decisions, on the fast tier.
 *
 * Everything the screen needs to know that is not a plain field copy is decided here: which row is
 * playing, where a row can go from the ends of the list, and what a row is keyed by. They are
 * one pure function over a [QueueSnapshot] for the reason `playerUiState` is: a decision inside a
 * `@Composable` can only be checked on a device, and this project's device tier is the one that
 * disappears.
 */
class QueueUiStateTest {

  private fun snapshotOf(currentIndex: Int, vararg titles: String) = QueueSnapshot(
    items = titles.map { QueueItem(mediaId = "id-$it", title = it, artist = "Test Artist") },
    currentIndex = currentIndex,
  )

  @Test
  fun `an empty queue has nothing to show`() {
    assertThat(queueUiState(QueueSnapshot.EMPTY, timeLeft = null)).isEqualTo(QueueUiState.Empty)
  }

  @Test
  fun `every queued item becomes a row, in queue order`() {
    val state = queueUiState(snapshotOf(0, "First", "Second", "Third"), timeLeft = null)

    assertThat(state).isInstanceOf(QueueUiState.Content::class.java)
    assertThat((state as QueueUiState.Content).rows.map { it.title })
      .containsExactly("First", "Second", "Third")
  }

  @Test
  fun `the row the player is on is the one marked as playing`() {
    val rows = contentOf(snapshotOf(1, "First", "Second", "Third")).rows

    assertThat(rows.map { it.isCurrent }).containsExactly(false, true, false)
  }

  @Test
  fun `a current index past the end of the queue marks no row as playing`() {
    val rows = contentOf(snapshotOf(7, "First", "Second")).rows

    assertThat(rows.map { it.isCurrent }).containsExactly(false, false)
  }

  @Test
  fun `a row carries the index the player knows it by, not its position among visible rows`() {
    val rows = contentOf(snapshotOf(0, "First", "Second", "Third")).rows

    assertThat(rows.map { it.index }).containsExactly(0, 1, 2)
  }

  /**
   * The same song queued twice is two rows, and they are two *different* rows to Compose.
   *
   * A `LazyColumn` keyed on `mediaId` alone throws `IllegalArgumentException: Key "id-Repeat" was
   * already used` the moment a user adds one track twice -- which is an ordinary thing to do to a
   * queue, and not something any other list in this app can meet, because a library never shows one
   * album twice.
   */
  @Test
  fun `the same song queued twice gets two distinct keys`() {
    val rows = contentOf(snapshotOf(0, "Repeat", "Repeat")).rows

    assertThat(rows.map { it.key }).doesNotHaveDuplicates()
  }

  private fun contentOf(snapshot: QueueSnapshot) = queueUiState(snapshot, timeLeft = null) as QueueUiState.Content

  // ---- what the header says, and where the list opens ------------------------------------------
  //
  // Both read the same `currentPosition`, which is why it is a field and not two independent
  // searches through `rows`: a header that says "2 of 3" while the list opens on row 5 is worse
  // than either mistake alone.

  @Test
  fun `the header counts the playing row from one`() {
    assertThat(contentOf(snapshotOf(1, "First", "Second", "Third")).summary).isEqualTo("2 of 3")
  }

  @Test
  fun `a queue with nothing playing is counted rather than positioned`() {
    assertThat(contentOf(snapshotOf(7, "First", "Second")).summary).isEqualTo("2 tracks")
  }

  @Test
  fun `one track with nothing playing is a track and not a tracks`() {
    assertThat(contentOf(snapshotOf(7, "Only")).summary).isEqualTo("1 track")
  }

  @Test
  fun `the list opens on the row that is playing`() {
    assertThat(contentOf(snapshotOf(2, "First", "Second", "Third")).currentPosition).isEqualTo(2)
  }

  @Test
  fun `a queue with nothing playing opens at the top`() {
    assertThat(contentOf(snapshotOf(7, "First", "Second")).currentPosition).isNull()
  }

  /**
   * A row keeps its key while it is moved, or the list would take it for another row and jump
   * instead of sliding.
   */
  @Test
  fun `moving a row does not change what any row is keyed by`() {
    val before = contentOf(snapshotOf(0, "First", "Second", "Third")).rows.map { it.key }
    val after = contentOf(snapshotOf(0, "Third", "First", "Second")).rows.map { it.key }

    assertThat(after).containsExactlyInAnyOrderElementsOf(before)
  }

  // ---- moving a row without dragging it -----------------------------------------------------------
  //
  // Media3's `moveMediaItem(from, to)` takes the place the item *ends up at*, so "up" is one less and
  // "down" is one more. On a queue of two both mistakes give the same list, hence four rows.

  @Test
  fun `a row in the middle can go up, down and to the top`() {
    val row = contentOf(snapshotOf(0, "First", "Second", "Third", "Fourth")).rows[2]

    assertThat(row.moves)
      .containsExactly(RowMove("Move up", 1), RowMove("Move down", 3), RowMove("Move to top", 0))
  }

  @Test
  fun `the ends of the queue offer only the moves there are`() {
    val rows = contentOf(snapshotOf(0, "First", "Second", "Third", "Fourth")).rows

    assertThat(rows.first().moves).containsExactly(RowMove("Move down", 1))
    assertThat(rows.last().moves).containsExactly(RowMove("Move up", 2), RowMove("Move to top", 0))
    // For the second row, one up is the top.
    assertThat(rows[1].moves).containsExactly(RowMove("Move up", 0), RowMove("Move down", 2))
    assertThat(contentOf(snapshotOf(0, "Alone")).rows.single().moves).isEmpty()
  }

  // ---- the header's own actions -------------------------------------------------------------------

  @Test
  fun `a queue of one has nothing to clear`() {
    assertThat(contentOf(snapshotOf(0, "Alone")).canClear).isFalse()
    assertThat(contentOf(snapshotOf(0, "First", "Second")).canClear).isTrue()
  }

  @Test
  fun `shuffling is offered while there is something to shuffle`() {
    assertThat(contentOf(snapshotOf(0, "First", "Second", "Third")).canShuffleNext).isTrue()
    assertThat(contentOf(snapshotOf(1, "First", "Second", "Third")).canShuffleNext).isFalse()
  }

  // ---- how long is left ---------------------------------------------------------------------------

  private val tenMinutes = QueueSnapshot(
    items = listOf(QueueItem("a", "A", null, durationMs = 600_000L)),
    currentIndex = 0,
  )

  private fun playing(positionMs: Long = 0L, repeat: Repeat? = Repeat.OFF) =
    PlaybackState.NOTHING_PLAYING.copy(mediaId = "a", positionMs = positionMs, repeat = repeat)

  @Test
  fun `the time that is left is said in minutes and hours`() {
    assertThat(timeLeft(tenMinutes, playing())).isEqualTo("10 min left")
    assertThat(timeLeft(tenMinutes, playing(positionMs = 545_000L))).isEqualTo("1 min left")
    assertThat(timeLeft(tenMinutes, playing(positionMs = 590_000L))).isEqualTo("less than a minute left")
    val long = tenMinutes.copy(items = List(13) { QueueItem("$it", "$it", null, durationMs = 600_000L) })
    assertThat(timeLeft(long, playing())).isEqualTo("2 h 10 min left")
    assertThat(timeLeft(long.copy(items = long.items.take(12)), playing())).isEqualTo("2 h left")
  }

  @Test
  fun `a queue that starts again has no time left to tell`() {
    assertThat(timeLeft(tenMinutes, playing(repeat = Repeat.ALL))).isNull()
    assertThat(timeLeft(tenMinutes, playing(repeat = Repeat.ONE))).isNull()
    // A speaker that cannot repeat plays to the end.
    assertThat(timeLeft(tenMinutes, playing(repeat = null))).isEqualTo("10 min left")
  }

  @Test
  fun `a book does not say it here, where nothing knows how fast it is read`() {
    val book = tenMinutes.copy(items = tenMinutes.items.map { it.copy(isBook = true) })

    assertThat(timeLeft(book, playing())).isNull()
  }

  @Test
  fun `a queue of unknown length says nothing`() {
    assertThat(timeLeft(snapshotOf(0, "First"), playing())).isNull()
  }
}
