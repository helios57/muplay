package io.github.helios57.nitrosonic.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation3.runtime.NavKey
import io.github.helios57.nitrosonic.designsystem.component.Message
import io.github.helios57.nitrosonic.designsystem.component.ScreenHeader
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing

/** The heading. Asserted by `SettingsScreenTest`. */
const val SETTINGS_TITLE: String = "Settings"

/**
 * Shown when the multibound set is empty, which is the state a build with casting removed is in.
 *
 * Worth a sentence rather than a blank screen: "there is nothing to configure" is information, and
 * an empty column is indistinguishable from a screen that failed to load.
 */
const val SETTINGS_EMPTY: String = "There is nothing to configure yet."

/**
 * The settings screen.
 *
 * It renders [SettingsSection]s and knows nothing else -- see that interface's own documentation
 * for why the arrow points this way, and `ConventionTest`'s `the settings slot never learns what is
 * in it` for the rule that keeps it pointing this way.
 */
@Composable
fun SettingsScreen(
  onBack: () -> Unit,
  onNavigate: (NavKey) -> Unit,
  modifier: Modifier = Modifier,
  viewModel: SettingsViewModel = hiltViewModel(),
) {
  SettingsScreen(
    sections = viewModel.sections,
    onBack = onBack,
    onNavigate = onNavigate,
    modifier = modifier,
  )
}

/**
 * The stateless half, so that the screen can be composed on a device with sections written by hand
 * and no Hilt graph at all -- the same split `:feature:player`'s screens use, and the reason this
 * module's Compose coverage is measurable without an application component.
 */
@Composable
fun SettingsScreen(
  sections: List<SettingsSection>,
  onBack: () -> Unit,
  onNavigate: (NavKey) -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(modifier = modifier.fillMaxSize()) {
    ScreenHeader(title = SETTINGS_TITLE, onBack = onBack)
    Sections(sections, onNavigate)
  }
}

@Composable
private fun Sections(sections: List<SettingsSection>, onNavigate: (NavKey) -> Unit) {
  Column(
    modifier = Modifier
      .fillMaxWidth()
      // Scrollable, not a `LazyColumn`: the number of sections is bounded by the number of feature
      // modules in the build, and a `LazyColumn` would only compose the visible ones -- which is
      // wrong for a screen whose sections each own a subscription to their own preference.
      .verticalScroll(rememberScrollState())
      .padding(
        start = NitrosonicSpacing.gutter,
        end = NitrosonicSpacing.gutter,
        top = NitrosonicSpacing.sm,
        bottom = NitrosonicSpacing.lg,
      ),
    verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.lg),
  ) {
    // The shared component rather than a top-left `Text`, which is what this was. A sentence
    // pinned to the top-left corner of an otherwise blank screen reads as a rendering accident;
    // `Message` centres it with room around it, which reads as the app answering. Same sentence,
    // and `SettingsScreenTest` still finds it by exactly that string.
    if (sections.isEmpty()) {
      Message(text = SETTINGS_EMPTY)
    }

    sections.forEachIndexed { index, section ->
      // `outlineVariant`, the palette's quietest rule: a section boundary is structure, and a
      // divider dark enough to read as a line of its own competes with the sections either side.
      if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
      // Passed through untouched. This screen never inspects a key, never holds one, and has no
      // list of the ones that exist -- see `SettingsSection`'s own note on why that is the point.
      section.Content(onNavigate)
    }
  }
}
