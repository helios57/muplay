package io.github.helios57.nitrosonic.player

import io.github.helios57.nitrosonic.media.PlaybackState
import io.github.helios57.nitrosonic.media.QueueItem
import io.github.helios57.nitrosonic.media.QueueSnapshot
import io.github.helios57.nitrosonic.media.Repeat

/**
 * What the queue screen renders.
 *
 * A sealed interface for the same reason [PlayerUiState] is one: a `when` over it is exhaustive at
 * every call site, so a state added later cannot be silently left un-drawn.
 */
sealed interface QueueUiState {

  /** Nothing is queued. The screen says so rather than drawing an empty list. */
  data object Empty : QueueUiState

  data class Content(
    val rows: List<QueueRow>,
    /** How long the rest of the queue plays, or `null` where that cannot be said. See [timeLeft]. */
    val timeLeft: String?,
    val canShuffleNext: Boolean,
  ) : QueueUiState {

    /** Clearing leaves the playing track, so a queue of one is as clear as it gets. */
    val canClear: Boolean get() = rows.size > 1

    /**
     * Where the playing row sits in [rows], or `null` when none of them is playing.
     *
     * Computed once here rather than searched for twice, because two callers want it and they must
     * agree: the header counts from it and the list scrolls to it. A header reading "2 of 3" over a
     * list opened on row 5 is a worse screen than either mistake on its own.
     *
     * `null` is a real answer and not a missing one. [QueueSnapshot.currentIndex] can name an item
     * the timeline no longer has -- that class's own header says why -- and the honest thing to
     * draw then is a count, not a position.
     */
    val currentPosition: Int? get() = rows.indexOfFirst { it.isCurrent }.takeIf { it >= 0 }

    /**
     * The one line under the title: where playback is, or how much is waiting.
     *
     * "2 of 3" is what a listener wants nine times in ten -- how far through this queue am I -- and
     * it is only answerable while something in the queue is playing. Otherwise the queue is a pile
     * of tracks and its size is the only true thing to say about it.
     */
    val summary: String
      get() {
        val position = currentPosition ?: return if (rows.size == 1) {
          "1 track"
        } else {
          "${rows.size} tracks"
        }
        return "${position + 1} of ${rows.size}"
      }
  }
}

/**
 * One line of the queue.
 *
 * @property index what the **player** calls this row, which is what every edit is addressed by.
 *   Kept as a field rather than left to the `itemsIndexed` the screen happens to use, so that the
 *   number sent to [io.github.helios57.nitrosonic.media.QueueEditor] comes from the snapshot the row was built from
 *   and not from a position in whatever list the screen drew.
 * @property key what Compose identifies this row by across recompositions. **Not [mediaId]**: see
 *   `the same song queued twice gets two distinct keys`. And not [index] either, which is what a move
 *   changes: a list that is to slide has to find its rows again.
 * @property moves where this row can go without being dragged. A screen reader offers them.
 */
data class QueueRow(
  val index: Int,
  val mediaId: String,
  val title: String,
  val artist: String?,
  val isCurrent: Boolean,
  val key: String,
  val moves: List<RowMove>,
)

/** One way to move a row: what it is called, and the index the row ends up at. */
data class RowMove(val label: String, val to: Int)

/**
 * Pure mapping, on the fast tier, for the reason `playerUiState` is a function and not a
 * `ViewModel` method.
 *
 * The moves go through [QueueSnapshot.canMove] rather than comparing `index` against
 * `rows.lastIndex` here, so that "which indices exist" has exactly one definition and the screen
 * cannot offer a move the editor will then refuse.
 */
internal fun queueUiState(snapshot: QueueSnapshot, timeLeft: String?): QueueUiState =
  if (snapshot.items.isEmpty()) {
    QueueUiState.Empty
  } else {
    val copies = HashMap<String, Int>()
    QueueUiState.Content(
      timeLeft = timeLeft,
      canShuffleNext = snapshot.canShuffleNext,
      rows = snapshot.items.mapIndexed { index, item ->
        QueueRow(
          index = index,
          mediaId = item.mediaId,
          title = item.title,
          artist = item.artist,
          isCurrent = index == snapshot.currentIndex,
          key = "${copies.merge(item.mediaId, 1, Int::plus)}:${item.mediaId}",
          moves = listOf(
            RowMove(MOVE_UP_LABEL, index - 1),
            RowMove(MOVE_DOWN_LABEL, index + 1),
            RowMove(MOVE_TO_TOP_LABEL, 0),
          ).filter { snapshot.canMove(from = index, to = it.to) }.distinctBy(RowMove::to),
        )
      },
    )
  }

/**
 * How long [queue] still plays, to the minute.
 *
 * Nothing for a queue that begins again when it ends, and nothing for a book: it is read at a speed
 * of its own, and its screen says how much of it is left.
 */
internal fun timeLeft(queue: QueueSnapshot, playback: PlaybackState): String? {
  val repeats = playback.repeat == Repeat.ALL || playback.repeat == Repeat.ONE
  if (repeats || queue.items.any(QueueItem::isBook)) return null
  val minutes = ((queue.leftMs(playback.positionMs) ?: return null) + MINUTE_MS / 2) / MINUTE_MS
  val hours = minutes / 60
  return when {
    minutes == 0L -> "less than a minute left"
    hours == 0L -> "$minutes min left"
    minutes % 60 == 0L -> "$hours h left"
    else -> "$hours h ${minutes % 60} min left"
  }
}

private const val MINUTE_MS = 60_000L
