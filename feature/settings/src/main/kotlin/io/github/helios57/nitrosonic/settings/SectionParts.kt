package io.github.helios57.nitrosonic.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing

/**
 * One setting that is on or off: its name, one sentence, and the switch.
 *
 * The whole row is the control and the [Switch] in it is not a second one. The row's height is said
 * out loud because the switch's own 48dp do not reach it.
 */
@Composable
fun SwitchRow(
  title: String,
  summary: String,
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  modifier: Modifier = Modifier,
) {
  Row(
    modifier = modifier
      .fillMaxWidth()
      .heightIn(min = NitrosonicSpacing.minTouchTarget)
      .toggleable(value = checked, onValueChange = onCheckedChange, role = Role.Switch)
      .padding(vertical = NitrosonicSpacing.xs),
    horizontalArrangement = Arrangement.spacedBy(NitrosonicSpacing.lg),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(
      modifier = Modifier.weight(1f),
      verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.xs),
    ) {
      Text(text = title, style = MaterialTheme.typography.titleMedium)
      Text(
        text = summary,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    Switch(checked = checked, onCheckedChange = null)
  }
}

/**
 * The rest of what there is to say about a section, closed until somebody asks.
 *
 * Nothing that has to be read before the setting is changed belongs in here: most people never open
 * it. [about] is the section's title, so that a screen reader does not say the same three words for
 * every section.
 */
@Composable
fun MoreAbout(about: String, text: String, modifier: Modifier = Modifier) {
  var open by rememberSaveable { mutableStateOf(false) }
  Column(modifier = modifier.fillMaxWidth()) {
    TextButton(
      onClick = { open = !open },
      // No side padding: the words start where the section's own do.
      contentPadding = PaddingValues(vertical = NitrosonicSpacing.sm),
      modifier = Modifier.semantics { contentDescription = moreAboutDescription(about, open) },
    ) {
      Text(moreAboutLabel(open))
    }
    if (open) {
      Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}
