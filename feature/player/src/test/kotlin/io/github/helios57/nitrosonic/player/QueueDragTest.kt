package io.github.helios57.nitrosonic.player

import io.github.helios57.nitrosonic.media.QueueItem
import io.github.helios57.nitrosonic.media.QueueSnapshot
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Where a row that is being dragged goes, and what the list shows meanwhile. */
class QueueDragTest {

  private fun rowsOf(vararg titles: String, currentIndex: Int = 0): List<QueueRow> {
    val snapshot = QueueSnapshot(titles.map { QueueItem("id-$it", it, null) }, currentIndex)
    return (queueUiState(snapshot, timeLeft = null) as QueueUiState.Content).rows
  }

  private fun List<QueueRow>.keys() = map { it.key }

  // ---- what the list shows ------------------------------------------------------------------------

  @Test
  fun `the list shows the row where it would land`() {
    val rows = rowsOf("A", "B", "C", "D")

    assertThat(rows.during(RowDrag(rows.keys(), from = 0, to = 2)).map { it.title }).containsExactly("B", "C", "A", "D")
    assertThat(rows.during(RowDrag(rows.keys(), from = 3, to = 1)).map { it.title }).containsExactly("A", "D", "B", "C")
    assertThat(rows.during(null)).isEqualTo(rows)
  }

  @Test
  fun `a track that ends under the finger moves the mark and not the rows`() {
    val rows = rowsOf("A", "B", "C")
    val drag = RowDrag(rows.keys(), from = 0, to = 2)

    val shown = rowsOf("A", "B", "C", currentIndex = 1).during(drag)

    assertThat(shown.map { it.title }).containsExactly("B", "C", "A")
    assertThat(shown.single { it.isCurrent }.title).isEqualTo("B")
  }

  @Test
  fun `another queue under the finger is shown as it is`() {
    val drag = RowDrag(rowsOf("A", "B", "C").keys(), from = 0, to = 2)

    assertThat(rowsOf("B", "C").during(drag).map { it.title }).containsExactly("B", "C")
    assertThat(rowsOf("X", "Y", "Z").during(drag).map { it.title }).containsExactly("X", "Y", "Z")
  }

  // ---- which slot the row is over -------------------------------------------------------------------

  /** Three rows of 100, from 0. */
  private val spans = listOf(RowSpan(0, 0, 100), RowSpan(1, 100, 100), RowSpan(2, 200, 100))

  @Test
  fun `a row takes a place once it covers half of the row that has it`() {
    fun slotAt(slot: Int, top: Float) = slotFor(slot, top, bottom = top + 100f, spans)
    assertThat(slotAt(slot = 0, top = 49f)).isEqualTo(0)
    assertThat(slotAt(slot = 0, top = 51f)).isEqualTo(1)
    assertThat(slotAt(slot = 0, top = 151f)).isEqualTo(2)
    assertThat(slotAt(slot = 2, top = 151f)).isEqualTo(2)
    assertThat(slotAt(slot = 2, top = 149f)).isEqualTo(1)
    assertThat(slotAt(slot = 2, top = 49f)).isEqualTo(0)
  }

  @Test
  fun `a short row carried past a tall one does not go back and forth`() {
    // 48 high, over one of 100: past its middle the two change places...
    val before = listOf(RowSpan(0, 0, 48), RowSpan(1, 48, 100))
    assertThat(slotFor(slot = 0, top = 51f, bottom = 99f, before)).isEqualTo(1)
    // ...and at the same place on the screen it stays there.
    val after = listOf(RowSpan(0, 0, 100), RowSpan(1, 100, 48))
    assertThat(slotFor(slot = 1, top = 51f, bottom = 99f, after)).isEqualTo(1)
  }

  // ---- scrolling at the edges -----------------------------------------------------------------------

  private fun speed(top: Float, moved: Float) =
    edgeSpeed(top = top, height = 100f, moved = moved, start = 0f, end = 1_000f, edge = 50f)

  @Test
  fun `the list scrolls when the row is carried to an edge, faster the further`() {
    assertThat(speed(top = 400f, moved = 100f)).isZero()
    assertThat(speed(top = 875f, moved = 100f)).isEqualTo(0.5f)
    assertThat(speed(top = 1_200f, moved = 100f)).isEqualTo(1f)
    assertThat(speed(top = 25f, moved = -100f)).isEqualTo(-0.5f)
    assertThat(speed(top = -300f, moved = -100f)).isEqualTo(-1f)
  }

  @Test
  fun `a row picked up at an edge does not set the list off by itself`() {
    assertThat(speed(top = 0f, moved = 5f)).isZero()
    assertThat(speed(top = 900f, moved = -5f)).isZero()
  }
}
