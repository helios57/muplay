package io.github.helios57.muplay.settings

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import io.github.helios57.muplay.designsystem.theme.MuPlaySpacing
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow

const val OFTEN_PLAYED_TITLE: String = "Often played songs"

const val OFTEN_PLAYED_CLEAR_LABEL: String = "Clear often played songs"

const val OFTEN_PLAYED_NONE: String = "None on this phone yet."

/** What the section shows. [songs] and [bytes] are what is on the phone now, on or off. */
data class OftenPlayedState(val enabled: Boolean, val songs: Int, val bytes: Long)

/**
 * What the section needs, and all this module knows about it: the audio and the counts belong to
 * modules the settings screen does not name, so `:app` supplies this. Neither call waits, because
 * the listener may leave the screen in the same gesture.
 */
interface OftenPlayedControl {
  val state: Flow<OftenPlayedState>

  /** The most these songs may ever take. */
  val maxBytes: Long

  fun setEnabled(enabled: Boolean)

  /** Deletes the songs and forgets how often anything was played. */
  fun clear()
}

/** Whether songs that are played often stay on the phone, what they take up, and a way to undo it. */
class OftenPlayedSection @Inject constructor(private val control: OftenPlayedControl) : SettingsSection {

  /** Between the server and casting: it is about this phone and what is on it. */
  override val order: Int = 150

  @Composable
  override fun Content(onNavigate: (NavKey) -> Unit) {
    val state by control.state.collectAsStateWithLifecycle(INITIAL)
    OftenPlayedSummary(state, control.maxBytes, onEnabledChange = control::setEnabled, onClear = control::clear)
  }

  private companion object {
    /** The shipped defaults, for the frame before the stores answer. */
    val INITIAL = OftenPlayedState(enabled = true, songs = 0, bytes = 0)
  }
}

@Composable
internal fun OftenPlayedSummary(
  state: OftenPlayedState,
  maxBytes: Long,
  onEnabledChange: (Boolean) -> Unit,
  onClear: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(MuPlaySpacing.sm),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .heightIn(min = MuPlaySpacing.minTouchTarget)
        .toggleable(value = state.enabled, onValueChange = onEnabledChange, role = Role.Switch)
        .padding(vertical = MuPlaySpacing.xs),
      horizontalArrangement = Arrangement.spacedBy(MuPlaySpacing.lg),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = OFTEN_PLAYED_TITLE,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.weight(1f),
      )
      Switch(checked = state.enabled, onCheckedChange = null)
    }

    Text(
      text = oftenPlayedExplanation(Formatter.formatShortFileSize(context, maxBytes)),
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
      text = oftenPlayedUsage(state.songs, Formatter.formatShortFileSize(context, state.bytes)),
      style = MaterialTheme.typography.bodyMedium,
    )
    // Offered with nothing kept, too: it also forgets how often everything was played.
    OutlinedButton(onClick = onClear) { Text(OFTEN_PLAYED_CLEAR_LABEL) }
  }
}

internal fun oftenPlayedExplanation(max: String): String =
  "Music you keep coming back to stays on this phone, up to $max, and plays without a connection. " +
    "Nothing is downloaded for this over a metered connection."

internal fun oftenPlayedUsage(songs: Int, size: String): String = when (songs) {
  0 -> OFTEN_PLAYED_NONE
  1 -> "1 song on this phone, $size"
  else -> "$songs songs on this phone, $size"
}
