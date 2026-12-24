package io.github.helios57.nitrosonic.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.MusicLibrary

/**
 * One library and what it holds: music or audiobooks. Setup asks it once and the settings offer it
 * again.
 *
 * The two colours are the two voices of the app, shown here as the answer to a question: a library
 * of audiobooks is amber here, and the shelf it becomes is amber for the same reason.
 *
 * The words on the buttons are cleared for a screen reader, which hears [LibraryUse.description]
 * instead. Cleared and not only overridden, because a server's libraries are usually called
 * "Music" and "Audiobooks" too, and the name above must stay the one text that says so.
 */
@Composable
internal fun LibraryTagCard(library: MusicLibrary, onRoleChosen: (Int, LibraryRole) -> Unit) {
  Surface(
    shape = MaterialTheme.shapes.medium,
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier.padding(NitrosonicSpacing.lg),
      verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm),
    ) {
      Text(text = library.name, style = MaterialTheme.typography.titleMedium)
      // Zero, and not the row's default overlap: the two would share a line of pixels.
      SingleChoiceSegmentedButtonRow(space = Dp.Hairline, modifier = Modifier.fillMaxWidth()) {
        LibraryUse.entries.forEach { use ->
          SegmentedButton(
            selected = library.role == use.role,
            onClick = { onRoleChosen(library.id, use.role) },
            shape = SegmentedButtonDefaults.itemShape(use.ordinal, LibraryUse.entries.size),
            colors = when (use) {
              LibraryUse.Music -> SegmentedButtonDefaults.colors(
                activeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                activeContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
              )
              LibraryUse.Audiobooks -> SegmentedButtonDefaults.colors(
                activeContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
                activeContentColor = MaterialTheme.colorScheme.onTertiaryContainer,
              )
            },
            modifier = Modifier.semantics { contentDescription = use.description(library.name) },
          ) {
            Text(use.label, modifier = Modifier.clearAndSetSemantics {})
          }
        }
      }
    }
  }
}
