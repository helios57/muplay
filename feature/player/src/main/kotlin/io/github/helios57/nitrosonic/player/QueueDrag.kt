package io.github.helios57.nitrosonic.player

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicIcons
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * One row on its way from [from] to [to], both places in the player's queue.
 *
 * @property keys the queue it was picked up in. In any other one these two numbers mean nothing.
 */
internal data class RowDrag(val keys: List<String>, val from: Int, val to: Int)

/** The rows as the list shows them during [drag]: the row is already where it would land. */
internal fun List<QueueRow>.during(drag: RowDrag?): List<QueueRow> =
  if (drag == null || map(QueueRow::key) != drag.keys) {
    this
  } else {
    toMutableList().also { rows -> rows.add(drag.to, rows.removeAt(drag.from)) }
  }

/** One visible row: which it is, where it begins and how high it is. */
internal data class RowSpan(val index: Int, val start: Int, val size: Int) {
  val middle: Float get() = start + size / 2f
}

/**
 * The place a row has reached that is drawn from [top] to [bottom], coming from [slot].
 *
 * It takes a place when the edge it moves with is past the middle of the row that has it. For two
 * rows of one height that is half a row. For two of different heights it is the same point on the way
 * back, so that they do not change places back and forth under a finger that rests.
 */
internal fun slotFor(slot: Int, top: Float, bottom: Float, spans: List<RowSpan>): Int =
  spans.lastOrNull { it.index > slot && bottom > it.middle }?.index
    ?: spans.firstOrNull { it.index < slot && top < it.middle }?.index
    ?: slot

/**
 * How fast the list runs along under a row carried to one of its ends: -1 up, 1 down, 0 not at all.
 *
 * Only in the direction the row was [moved], or picking up the first row would set the list off.
 */
internal fun edgeSpeed(
  top: Float,
  height: Float,
  moved: Float,
  start: Float,
  end: Float,
  edge: Float,
): Float {
  val pastEnd = top + height - (end - edge)
  val pastStart = start + edge - top
  return when {
    moved > 0f && pastEnd > 0f -> (pastEnd / edge).coerceAtMost(1f)
    moved < 0f && pastStart > 0f -> -(pastStart / edge).coerceAtMost(1f)
    else -> 0f
  }
}

/**
 * The row under the finger, and what the list does about it.
 *
 * The player hears of a drag once, when the row is let go. Until it has answered, the list goes on
 * showing the row where it was put.
 */
@Stable
internal class RowDragState(
  private val list: LazyListState,
  private val scope: CoroutineScope,
  private val onMove: (from: Int, to: Int) -> Unit,
) {

  /** What [during] draws. It outlives the finger until the queue has changed. */
  var drag: RowDrag? by mutableStateOf(null)
    private set

  /** The key of the row that is drawn where the finger has it and not where the list has it. */
  var lifted: String? by mutableStateOf(null)
    private set

  private var isHeld by mutableStateOf(false)
  private var top by mutableFloatStateOf(0f)
  private var pickedUpAt = 0f
  private var settling: Job? = null

  fun pickUp(key: String, keys: List<String>) {
    val index = keys.indexOf(key)
    val row = row(key)
    if (index < 0 || row == null) return
    settling?.cancel()
    drag = RowDrag(keys, from = index, to = index)
    lifted = key
    isHeld = true
    pickedUpAt = row.offset.toFloat()
    top = pickedUpAt
  }

  fun carry(by: Float) {
    if (isHeld) top += by
  }

  fun letGo() {
    if (!isHeld) return
    settleSlot()
    isHeld = false
    val done = drag ?: return
    if (done.from != done.to) onMove(done.from, done.to)
    val key = done.keys[done.from]
    settling = scope.launch {
      val from = row(key)?.let(::drawnTop) ?: top
      animate(initialValue = 1f, targetValue = 0f) { still, _ ->
        row(key)?.let { row -> top = row.offset + (from - row.offset) * still }
      }
      lifted = null
      // The queue can refuse, when it has just become another one. Then nothing will change.
      delay(ANSWER_MILLIS)
      if (drag == done) drag = null
    }
  }

  /** The gesture was taken away, or the queue it was made in is gone. */
  fun giveUp() {
    settling?.cancel()
    isHeld = false
    lifted = null
    drag = null
  }

  /** The queue is now [keys]. A drag can only go on in the one it began in. */
  fun onQueue(keys: List<String>) {
    if (drag?.keys == keys) return
    // Let go already, this is the answer, and the row may finish what it is doing.
    if (isHeld) giveUp() else drag = null
  }

  /** How far from its place in the list the row [key] is drawn. */
  fun shiftOf(key: String): Float = row(key)?.let { drawnTop(it) - it.offset } ?: 0f

  /** Keeps the row's place in the list up with the row. */
  suspend fun follow() = snapshotFlow { top to list.layoutInfo }.collect { if (isHeld) settleSlot() }

  suspend fun scrollAtTheEdges(edge: Float, pixelsPerSecond: Float) =
    snapshotFlow { sign(speed(edge)) }.collectLatest { direction ->
      if (direction == 0f) return@collectLatest
      var last = withFrameNanos { it }
      do {
        val now = withFrameNanos { it }
        val scrolled = list.dispatchRawDelta(speed(edge) * pixelsPerSecond * (now - last) / NANOS_PER_SECOND)
        last = now
      } while (scrolled != 0f)
    }

  private fun settleSlot() {
    val drag = drag ?: return
    val row = row(drag.keys[drag.from]) ?: return
    // The list has not caught up with the last change yet. It says so when it has.
    if (row.index != drag.to) return
    val spans = list.layoutInfo.visibleItemsInfo.map { RowSpan(it.index, it.offset, it.size) }
    val to = slotFor(drag.to, top, top + row.size, spans)
    if (to == drag.to) return
    this.drag = drag.copy(to = to)
    // A list holds on to its first visible row, and would run after it if that one changes places.
    list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
  }

  private fun speed(edge: Float): Float {
    val row = lifted?.takeIf { isHeld }?.let(::row) ?: return 0f
    val info = list.layoutInfo
    return edgeSpeed(
      top = top,
      height = row.size.toFloat(),
      moved = top - pickedUpAt,
      start = info.viewportStartOffset.toFloat(),
      end = info.viewportEndOffset.toFloat(),
      edge = edge,
    )
  }

  /** Inside the list, wherever the finger is: outside it nothing is drawn. */
  private fun drawnTop(row: LazyListItemInfo): Float {
    val info = list.layoutInfo
    val lowest = (info.viewportEndOffset - row.size).coerceAtLeast(info.viewportStartOffset)
    return top.coerceIn(info.viewportStartOffset.toFloat(), lowest.toFloat())
  }

  private fun row(key: String): LazyListItemInfo? =
    list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }

  private companion object {
    const val ANSWER_MILLIS = 1_000L
    const val NANOS_PER_SECOND = 1_000_000_000f
  }
}

@Composable
internal fun rememberRowDragState(
  list: LazyListState,
  keys: List<String>,
  onMove: (from: Int, to: Int) -> Unit,
): RowDragState {
  val scope = rememberCoroutineScope()
  val currentOnMove by rememberUpdatedState(onMove)
  val state = remember(list, scope) { RowDragState(list, scope) { from, to -> currentOnMove(from, to) } }
  val edge = with(LocalDensity.current) { NitrosonicSpacing.minTouchTarget.toPx() }
  LaunchedEffect(state, keys) { state.onQueue(keys) }
  LaunchedEffect(state) { state.follow() }
  LaunchedEffect(state, edge) { state.scrollAtTheEdges(edge, pixelsPerSecond = edge * EDGES_PER_SECOND) }
  return state
}

/** Where the row [key] is taken hold of. A screen reader has [QueueRow.moves] instead. */
@Composable
internal fun DragHandle(state: RowDragState, key: String, keys: List<String>) {
  val currentKeys by rememberUpdatedState(keys)
  val haptics = LocalHapticFeedback.current
  Box(
    modifier = Modifier
      .size(NitrosonicSpacing.minTouchTarget)
      .semantics { hideFromAccessibility() }
      .pointerInput(state, key) {
        detectVerticalDragGestures(
          onDragStart = {
            haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
            state.pickUp(key, currentKeys)
          },
          onDragEnd = state::letGo,
          onDragCancel = state::giveUp,
          onVerticalDrag = { change, by ->
            change.consume()
            state.carry(by)
          },
        )
      },
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      imageVector = NitrosonicIcons.DragHandle,
      contentDescription = DRAG_LABEL,
      tint = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.size(NitrosonicSpacing.xl),
    )
  }
}

/** The handle's name, for the tests: see [DragHandle]. */
const val DRAG_LABEL: String = "Drag to reorder"

/** At full speed about a screen of rows in a second. */
private const val EDGES_PER_SECOND = 14f
