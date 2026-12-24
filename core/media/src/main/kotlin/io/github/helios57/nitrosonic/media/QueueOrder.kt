package io.github.helios57.nitrosonic.media

import kotlin.math.abs
import kotlin.random.Random

/**
 * What a removal took out of the queue, and where it stood.
 *
 * Media ids and not items: an item carries its stream URL, and this goes up to the UI and back.
 *
 * [before] is the whole queue as it was, and [takenAt] the places in it that were taken.
 */
data class QueueUndo(val before: List<String>, val takenAt: List<IntRange>) {
  val taken: List<String> get() = takenAt.flatMap { run -> run.map(before::get) }
}

/** One insertion that [putBack] asks for. */
internal data class PutBack(val at: Int, val mediaIds: List<String>)

/** What "clear" takes: everything before the playing item and everything after it. */
internal fun aroundCurrent(currentIndex: Int, itemCount: Int): List<IntRange> =
  listOf(0 until currentIndex, currentIndex + 1 until itemCount).filterNot(IntRange::isEmpty)

/**
 * The insertions, in order, that bring back what [undo] names into a queue that is now [live].
 *
 * The queue can have moved on since. What goes back stands behind whatever still stands that used to
 * be in front of it, and failing that in front of what used to follow. Where neither is left the
 * queue is another one, and it is not touched. An item that is there already is not added again.
 */
internal fun putBack(live: List<String>, undo: QueueUndo): List<PutBack> {
  val queue = live.toMutableList()
  val there = live.groupingBy { it }.eachCount()
  val missing = undo.before.groupingBy { it }.eachCount()
    .mapValuesTo(HashMap()) { (id, wanted) -> wanted - (there[id] ?: 0) }
  return undo.takenAt.mapNotNull { run ->
    val ids = run.map(undo.before::get).filter { id ->
      val left = missing.getValue(id)
      missing[id] = left - 1
      left > 0
    }
    val at = placeFor(run, undo.before, queue)
    if (ids.isEmpty() || at == null) null else PutBack(at, ids).also { queue.addAll(at, ids) }
  }
}

private fun placeFor(run: IntRange, before: List<String>, queue: List<String>): Int? {
  if (queue.isEmpty()) return 0
  val still = queue.toSet()
  (run.first - 1 downTo 0).firstOrNull { before[it] in still }
    ?.let { return queue.nearest(before[it], it) + 1 }
  return (run.last + 1..before.lastIndex).firstOrNull { before[it] in still }
    ?.let { queue.nearest(before[it], it - run.count()) }
}

/** Where [id] is, and of several copies the one closest to [index]. */
private fun List<String>.nearest(id: String, index: Int): Int =
  indices.filter { this[it] == id }.minBy { abs(it - index) }

/**
 * [items] shuffled, and never in the order they were in: of two songs every other shuffle would be
 * a button that did nothing.
 */
internal fun <T> inAnotherOrder(items: List<T>, random: Random): List<T> =
  if (items.distinct().size < 2) items
  else generateSequence { items.shuffled(random) }.first { it != items }
