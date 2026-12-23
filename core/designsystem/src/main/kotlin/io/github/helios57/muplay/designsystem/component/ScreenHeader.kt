package io.github.helios57.muplay.designsystem.component

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.github.helios57.muplay.designsystem.theme.MuPlayIcons
import io.github.helios57.muplay.designsystem.theme.MuPlaySpacing

/**
 * The first line of every screen that was opened from another one: the way back, what the screen
 * is, and what can be done with all of it.
 *
 * It scrolls with nothing and belongs to the screen, not to `MuPlayApp`'s top bar, which only the
 * five sections have.
 *
 * Give it the full width of the screen. It brings its own margin, chosen so that the arrow itself
 * -- not the invisible square around it -- starts at [MuPlaySpacing.gutter], under which the rest
 * of the screen is aligned.
 *
 * @param title null for a screen whose own content already says it larger, an album for one.
 * @param backIcon [MuPlayIcons.ChevronDown] for a player, which was pulled up over a screen.
 */
@Composable
fun ScreenHeader(
  title: String?,
  onBack: () -> Unit,
  modifier: Modifier = Modifier,
  backIcon: ImageVector = MuPlayIcons.ArrowBack,
  backLabel: String = BACK_LABEL,
  actions: @Composable RowScope.() -> Unit = {},
) {
  Row(
    modifier = modifier
      .fillMaxWidth()
      .heightIn(min = MuPlaySpacing.minTouchTarget)
      .padding(horizontal = MuPlaySpacing.sm),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    IconButton(onClick = onBack) {
      Icon(
        imageVector = backIcon,
        contentDescription = backLabel,
        modifier = Modifier.size(MuPlaySpacing.xl),
      )
    }
    Text(
      text = title.orEmpty(),
      style = MaterialTheme.typography.titleLarge,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier
        .weight(1f)
        .padding(horizontal = MuPlaySpacing.xs)
        .then(if (title == null) Modifier else Modifier.semantics { heading() }),
    )
    actions()
  }
}

/** What the arrow is called, on every screen that has one. The journeys find it by this. */
const val BACK_LABEL: String = "Back"
