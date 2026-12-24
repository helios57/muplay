package io.github.helios57.nitrosonic.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.helios57.nitrosonic.media.QueueEdit
import io.github.helios57.nitrosonic.media.QueueEditor
import io.github.helios57.nitrosonic.media.QueueUndo
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** One line for the snackbar. With an [undo] it offers to take back what it reports. */
data class QueueMessage(val text: String, val undo: QueueUndo? = null)

/**
 * The part of the queue editor that is about what has already happened: what it did, and taking it
 * back. A seam for the reason [QueueControls] is one.
 */
interface QueueHistory {

  val edits: Flow<QueueEdit>

  suspend fun undo(undo: QueueUndo)
}

/** What is said about [edit], and what can be done about it. */
internal fun queueMessage(edit: QueueEdit): QueueMessage = QueueMessage(
  text = queueEditMessage(edit),
  undo = when (edit) {
    is QueueEdit.Removed -> edit.undo
    is QueueEdit.Cleared -> edit.undo
    is QueueEdit.Appended, is QueueEdit.InsertedNext, QueueEdit.OnlyBooks -> null
  },
)

/**
 * The sentence one queue edit is worth.
 *
 * Four forms and not two, because "Added 12 tracks to the queue" is what a user needs to read after
 * queueing an album and "Added to the queue (12)" is what a program needs to write. The count is
 * only ever spoken when it is more than one: a parenthetical "(1)" beside every single-track add is
 * noise on the common case.
 *
 * A plain function over a [QueueEdit], with no Android type in its signature, so the fast tier
 * holds this decision to a floor -- the same split `PlaybackFailure.of` records for the same
 * reason.
 */
internal fun queueEditMessage(edit: QueueEdit): String = when (edit) {
  is QueueEdit.Appended ->
    if (edit.trackCount == 1) QUEUE_ADDED_LABEL else "Added ${edit.trackCount} tracks to the queue"

  is QueueEdit.InsertedNext ->
    if (edit.trackCount == 1) QUEUE_NEXT_LABEL else "${edit.trackCount} tracks playing next"

  QueueEdit.OnlyBooks -> QUEUE_NO_BOOKS_LABEL

  is QueueEdit.Removed -> "Removed ${edit.title}"

  is QueueEdit.Cleared ->
    if (edit.trackCount == 1) "Removed 1 track from the queue"
    else "Removed ${edit.trackCount} tracks from the queue"
}

/**
 * Turns what the queue editor did into what the user is told.
 *
 * Holds no state and makes no decision -- [queueMessage] is the decision, and it is a pure
 * function with its own floor. This exists because `NitrosonicApp` is a composable and a `@Singleton`
 * is not something a composable may reach for; a view model is this app's only door to one.
 */
@HiltViewModel
class QueueFeedbackViewModel(private val history: QueueHistory) : ViewModel() {

  @Inject
  constructor(editor: QueueEditor) : this(
    object : QueueHistory {
      override val edits: Flow<QueueEdit> = editor.edits

      override suspend fun undo(undo: QueueUndo) = editor.undo(undo)
    },
  )

  /**
   * One message per edit that reached the timeline, and nothing while the app is not looking:
   * `QueueEditor.edits` has no replay, so a confirmation missed while backgrounded stays missed.
   * That is correct -- a snackbar is about a tap that just happened.
   */
  val messages: Flow<QueueMessage> = history.edits.map(::queueMessage)

  fun undo(undo: QueueUndo) {
    viewModelScope.launch { history.undo(undo) }
  }
}

/** Shown after appending one track. */
const val QUEUE_ADDED_LABEL: String = "Added to the queue"

/** Shown after inserting one track directly after what is playing. */
const val QUEUE_NEXT_LABEL: String = "Playing next"

/** Shown instead of either when what was tapped belongs to a book. */
const val QUEUE_NO_BOOKS_LABEL: String = "Audiobooks play on their own, not from the queue"

/**
 * The snackbar's action: go and look at what you just changed.
 *
 * A confirmation with nowhere to go is a confirmation you have to trust. This is also the only way
 * a user discovers the queue screen exists without first opening the player.
 */
const val QUEUE_VIEW_LABEL: String = "View"

/** The snackbar's action after something was taken out. */
const val QUEUE_UNDO_LABEL: String = "Undo"
