package io.github.helios57.nitrosonic.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.helios57.nitrosonic.designsystem.component.Message
import io.github.helios57.nitrosonic.designsystem.component.ScreenHeader
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicIcons
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing

/**
 * What plays after this — visible, and editable in place.
 *
 * **It renders the media session's timeline and nothing else.** There is no queue object in this
 * app; the timeline in the session *is* the queue, which is what makes this screen agree with the
 * lock screen, the car and the watch without anything having to keep them in step. Every edit here
 * goes to the player, and the list redraws from what the player reports afterwards -- so a row that
 * refuses to move is telling the truth about a queue that changed underneath the tap.
 *
 * Split into a stateful entry point and a **stateless** overload, the shape every screen in this
 * codebase uses and, here as in `PlayerScreen`, the thing that makes it testable at all: the
 * stateless one takes a [QueueUiState] and its lambdas, so a device test composes it against a
 * state built by hand with no media session and no Hilt graph.
 */
@Composable
fun QueueScreen(
  onBack: () -> Unit,
  modifier: Modifier = Modifier,
  viewModel: QueueViewModel = hiltViewModel(),
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  QueueScreen(
    uiState = uiState,
    onBack = onBack,
    onPlay = viewModel::jumpTo,
    onRemove = viewModel::remove,
    onMove = viewModel::move,
    onShuffleNext = viewModel::shuffleNext,
    onClear = viewModel::clear,
    modifier = modifier,
  )
}

@Composable
internal fun QueueScreen(
  uiState: QueueUiState,
  onBack: () -> Unit,
  onPlay: (Int) -> Unit,
  onRemove: (Int) -> Unit,
  onMove: (from: Int, to: Int) -> Unit,
  onShuffleNext: () -> Unit,
  onClear: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val listState = rememberLazyListState()
  // **Once per visit, and only once.** The queue arrives after the screen does -- `Empty` first,
  // then the timeline -- so there is nothing to scroll to at composition and this cannot be a
  // `LaunchedEffect(Unit)`. Scrolling on every change instead would be worse than not scrolling at
  // all: a track ending while the list is open would yank it out from under a reading finger.
  // `rememberSaveable`, so a rotation is not a second visit either.
  var hasScrolledToCurrent by rememberSaveable { mutableStateOf(false) }
  val currentPosition = (uiState as? QueueUiState.Content)?.currentPosition
  LaunchedEffect(currentPosition) {
    if (!hasScrolledToCurrent && currentPosition != null) {
      hasScrolledToCurrent = true
      listState.scrollToItem(currentPosition)
    }
  }

  Column(modifier = modifier.fillMaxSize()) {
    ScreenHeader(
      title = QUEUE_TITLE,
      onBack = onBack,
      actions = {
        if (uiState is QueueUiState.Content) QueueMenu(uiState, onShuffleNext, onClear)
      },
    )
    when (uiState) {
      // The app's one way of saying "nothing here"; see `PlayerScreen`'s own empty state.
      QueueUiState.Empty -> Box(
        modifier = Modifier
          .fillMaxSize()
          .padding(horizontal = NitrosonicSpacing.gutter),
        contentAlignment = Alignment.TopCenter,
      ) {
        Message(text = EMPTY_QUEUE_LABEL)
      }

      is QueueUiState.Content -> {
        QueueSummary(uiState)
        val keys = remember(uiState.rows) { uiState.rows.map(QueueRow::key) }
        val drag = rememberRowDragState(listState, keys, onMove)
        LazyColumn(
          state = listState,
          modifier = Modifier.fillMaxSize(),
          contentPadding = PaddingValues(
            start = NitrosonicSpacing.gutter,
            end = NitrosonicSpacing.gutter,
            bottom = NitrosonicSpacing.lg,
          ),
          verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.xs),
        ) {
          // Keyed by `row.key` and not by `mediaId`: the same track can legitimately be in a queue
          // twice, and a `LazyColumn` throws on a duplicate key. See `QueueUiState`'s own test.
          items(items = uiState.rows.during(drag.drag), key = { it.key }) { row ->
            val isLifted = drag.lifted == row.key
            QueueRowItem(
              row = row,
              isLifted = isLifted,
              onPlay = { onPlay(row.index) },
              onRemove = { onRemove(row.index) },
              onMove = { to -> onMove(row.index, to) },
              handle = { DragHandle(drag, row.key, keys) },
              modifier = if (isLifted) {
                Modifier
                  .zIndex(1f)
                  .graphicsLayer { translationY = drag.shiftOf(row.key) }
              } else {
                Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)
              },
            )
          }
        }
      }
    }
  }
}

/** "3 of 4", and how long that is. Two texts, so that neither is cut off by the other. */
@Composable
private fun QueueSummary(uiState: QueueUiState.Content) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = NitrosonicSpacing.gutter)
      .padding(bottom = NitrosonicSpacing.md),
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    listOfNotNull(uiState.summary, uiState.timeLeft).forEach { text ->
      Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

/** What is done to the whole queue. Behind a menu: a finger on its way back must not empty it. */
@Composable
private fun QueueMenu(uiState: QueueUiState.Content, onShuffleNext: () -> Unit, onClear: () -> Unit) {
  var open by remember { mutableStateOf(false) }
  Box {
    IconButton(onClick = { open = true }) {
      Icon(
        imageVector = NitrosonicIcons.More,
        contentDescription = QUEUE_ACTIONS_LABEL,
        modifier = Modifier.size(NitrosonicSpacing.xl),
      )
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
      DropdownMenuItem(
        text = { Text(SHUFFLE_NEXT_LABEL) },
        enabled = uiState.canShuffleNext,
        onClick = {
          open = false
          onShuffleNext()
        },
      )
      DropdownMenuItem(
        text = { Text(CLEAR_QUEUE_LABEL) },
        enabled = uiState.canClear,
        onClick = {
          open = false
          onClear()
        },
      )
    }
  }
}

/**
 * One queued track.
 *
 * The **row** plays it, the cross takes it out and the handle carries it. The three tile the row edge
 * to edge at 48dp and more, so none has to be grown into a neighbour -- the collision `TapTargets`'
 * sweep exists to catch.
 */
@Composable
private fun QueueRowItem(
  row: QueueRow,
  isLifted: Boolean,
  onPlay: () -> Unit,
  onRemove: () -> Unit,
  onMove: (to: Int) -> Unit,
  handle: @Composable () -> Unit,
  modifier: Modifier = Modifier,
) {
  Row(
    modifier = modifier
      .fillMaxWidth()
      .then(if (isLifted) Modifier.shadow(NitrosonicSpacing.lift, MaterialTheme.shapes.medium) else Modifier)
      .clip(MaterialTheme.shapes.medium)
      // The row that is playing is marked by a filled background rather than by coloured text: it
      // has to be findable in a list being scrolled fast, and a tint reads at arm's length where a
      // colour change on one line of type does not.
      .background(
        when {
          row.isCurrent -> MaterialTheme.colorScheme.secondaryContainer
          isLifted -> MaterialTheme.colorScheme.surfaceContainerHigh
          else -> Color.Transparent
        },
      )
      .heightIn(min = NitrosonicSpacing.minTouchTarget),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    // **The tap target is this column, not the whole row.** `Modifier.clickable` merges its
    // descendants' semantics, and a merging node has no children in the merged tree -- so a
    // button nested inside a clickable row would be tappable by a finger and invisible to
    // TalkBack's swipe navigation and to every merged-tree matcher. The same fix `AlbumScreen`'s
    // `TrackRow` carries.
    Column(
      modifier = Modifier
        .weight(1f)
        .clickable(onClick = onPlay)
        .semantics {
          // The filled background says it to the eye only.
          if (row.isCurrent) stateDescription = CURRENT_ROW_STATE
          // And the handle is for a finger that sees where it goes.
          customActions = row.moves.map { move ->
            CustomAccessibilityAction(move.label) {
              onMove(move.to)
              true
            }
          }
        }
        .heightIn(min = NitrosonicSpacing.minTouchTarget)
        .padding(start = NitrosonicSpacing.md, top = NitrosonicSpacing.sm, bottom = NitrosonicSpacing.sm),
      verticalArrangement = Arrangement.Center,
    ) {
      Text(
        text = row.title,
        style = MaterialTheme.typography.bodyLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (row.artist != null) {
        Text(
          text = row.artist,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
    IconButton(onClick = onRemove) {
      Icon(
        imageVector = NitrosonicIcons.Close,
        contentDescription = REMOVE_LABEL,
        modifier = Modifier.size(NitrosonicSpacing.xl),
      )
    }
    handle()
  }
}

/**
 * The strings this screen renders.
 *
 * Public because `:app`'s journeys and this module's own device tests find these controls by their
 * accessible names, and a retyped copy is a test that goes on passing after the screen stops saying
 * it -- the mechanism `AlbumScreen`'s `NOT_FOUND_LABEL` records at length.
 */
const val QUEUE_TITLE: String = "Play queue"

const val EMPTY_QUEUE_LABEL: String = "Nothing is queued yet."

/** The three ways a screen reader moves a row, as custom actions on it. */
const val MOVE_UP_LABEL: String = "Move up"

const val MOVE_DOWN_LABEL: String = "Move down"

const val MOVE_TO_TOP_LABEL: String = "Move to top"

const val REMOVE_LABEL: String = "Remove from queue"

/** The header's menu, and what is in it. */
const val QUEUE_ACTIONS_LABEL: String = "More for this queue"

const val SHUFFLE_NEXT_LABEL: String = "Shuffle what comes next"

const val CLEAR_QUEUE_LABEL: String = "Clear queue"

/** What a screen reader says of the row that is playing. */
internal const val CURRENT_ROW_STATE = "Playing now"
