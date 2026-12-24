package io.github.helios57.nitrosonic.media

import kotlin.random.Random
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Putting back what an edit took out, clearing around the playing item, and shuffling what follows.
 *
 * The undo is the part with traps in it: it is offered for ten seconds, and in ten seconds a track
 * can end, a car can skip, and somebody can start another album.
 */
class QueueOrderTest {

  private fun removed(before: List<String>, index: Int) = QueueUndo(before, listOf(index..index))

  /** [live] after the insertions an undo asks for, made the way the editor makes them. */
  private fun undone(live: List<String>, undo: QueueUndo): List<String> =
    live.toMutableList().also { queue ->
      putBack(live, undo).forEach { queue.addAll(it.at, it.mediaIds) }
    }

  // ---- what an edit takes out -------------------------------------------------------------------

  @Test
  fun `an undo knows what was taken, in queue order`() {
    val undo = QueueUndo(listOf("a", "b", "c", "d"), listOf(0..0, 2..3))

    assertThat(undo.taken).containsExactly("a", "c", "d")
  }

  @Test
  fun `clearing takes everything on both sides of what is playing`() {
    assertThat(aroundCurrent(currentIndex = 2, itemCount = 5)).containsExactly(0..1, 3..4)
  }

  @Test
  fun `clearing at either end takes the one side there is`() {
    assertThat(aroundCurrent(currentIndex = 0, itemCount = 3)).containsExactly(1..2)
    assertThat(aroundCurrent(currentIndex = 2, itemCount = 3)).containsExactly(0..1)
  }

  @Test
  fun `clearing a queue of one takes nothing`() {
    assertThat(aroundCurrent(currentIndex = 0, itemCount = 1)).isEmpty()
  }

  // ---- putting it back --------------------------------------------------------------------------

  @Test
  fun `a removed row goes back where it was`() {
    val before = listOf("a", "b", "c", "d")

    before.indices.forEach { index ->
      val live = before.filterIndexed { at, _ -> at != index }
      assertThat(undone(live, removed(before, index))).describedAs("row %s", index).isEqualTo(before)
    }
  }

  @Test
  fun `a cleared queue goes back around the track that was kept`() {
    val before = listOf("a", "b", "c", "d", "e")

    assertThat(undone(listOf("c"), QueueUndo(before, listOf(0..1, 3..4)))).isEqualTo(before)
  }

  @Test
  fun `a song queued twice goes back beside the right copy`() {
    val before = listOf("x", "a", "x", "b")

    assertThat(undone(listOf("x", "x", "b"), removed(before, 1))).isEqualTo(before)
    assertThat(undone(listOf("x", "a", "x"), removed(before, 3))).isEqualTo(before)
    assertThat(undone(listOf("a", "x", "b"), removed(before, 0))).isEqualTo(before)
  }

  @Test
  fun `what was queued since stays, behind what goes back`() {
    val before = listOf("a", "b", "c")

    assertThat(undone(listOf("b", "new"), QueueUndo(before, listOf(0..0, 2..2))))
      .containsExactly("a", "b", "c", "new")
  }

  @Test
  fun `a row whose neighbours have gone is placed by the next one that is left`() {
    val before = listOf("a", "b", "c", "d")

    // "b" and "d" have gone since.
    assertThat(undone(listOf("a"), removed(before, 2))).containsExactly("a", "c")
    // Nothing in front of it is left, so what followed it says where it was.
    assertThat(undone(listOf("d"), removed(before, 1))).containsExactly("b", "d")
  }

  @Test
  fun `the only row there was goes back into the empty queue`() {
    assertThat(undone(emptyList(), removed(listOf("a"), 0))).containsExactly("a")
  }

  @Test
  fun `a queue that was replaced is left alone`() {
    assertThat(putBack(listOf("other", "album"), removed(listOf("a", "b"), 0))).isEmpty()
    assertThat(putBack(listOf("other"), removed(listOf("a"), 0))).isEmpty()
  }

  @Test
  fun `a second undo changes nothing`() {
    val before = listOf("a", "b", "c")
    val undo = QueueUndo(before, listOf(0..0, 2..2))
    val once = undone(listOf("b"), undo)

    assertThat(undone(once, undo)).isEqualTo(before)
  }

  @Test
  fun `a song that has been queued again is not put back beside itself`() {
    val before = listOf("a", "b", "c")

    assertThat(undone(listOf("a", "c", "b"), removed(before, 1))).containsExactly("a", "c", "b")
  }

  // ---- shuffling what follows -------------------------------------------------------------------

  @Test
  fun `a shuffle keeps every item and changes the order`() {
    // Two items: an honest shuffle leaves them as they were half the time, which on screen is a
    // button that does nothing.
    repeat(20) { seed ->
      val order = inAnotherOrder(listOf("a", "b"), Random(seed))
      assertThat(order).containsExactly("b", "a")
    }
    assertThat(inAnotherOrder(List(9) { "$it" }, Random(1))).containsExactlyInAnyOrderElementsOf(List(9) { "$it" })
  }

  @Test
  fun `one song queued several times has no other order to be in`() {
    assertThat(inAnotherOrder(listOf("a", "a"), Random(1))).containsExactly("a", "a")
  }
}
