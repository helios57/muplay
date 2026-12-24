package io.github.helios57.nitrosonic.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.MusicLibrary
import io.github.helios57.nitrosonic.settings.MoreAbout
import io.github.helios57.nitrosonic.settings.SettingsSection
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

const val LIBRARIES_TITLE: String = "Libraries"

const val LIBRARIES_SUMMARY: String = "What each library on your server holds."

const val LIBRARIES_EXPLANATION: String =
  "Audiobooks have a shelf of their own, remember where you stopped, and are left out of music " +
    "shuffles.\n\n" +
    "This is only how Nitrosonic treats them. Nothing on your server is changed."

/** The libraries of the server and what the listener said each one is for. */
interface LibraryTags {
  val libraries: Flow<List<MusicLibrary>>

  suspend fun tag(musicFolderId: Int, role: LibraryRole)
}

/**
 * The question setup asks about each library, open for a second answer.
 *
 * Setup asks once, and a wrong tap there puts every audiobook among the music. Signing out and in
 * again was the only way back.
 */
class LibrariesSection @Inject constructor(
  private val tags: LibraryTags,
  @SetupScope private val scope: CoroutineScope,
) : SettingsSection {

  /** Right below the server they are on. */
  override val order: Int = 120

  @Composable
  override fun Content(onNavigate: (NavKey) -> Unit) {
    val libraries by tags.libraries.collectAsStateWithLifecycle(initialValue = emptyList())
    LibrariesSummary(libraries, onRoleChosen = { id, role -> scope.launch { tags.tag(id, role) } })
  }
}

/** Nothing at all without a library: the section above already says there is no server. */
@Composable
internal fun LibrariesSummary(
  libraries: List<MusicLibrary>,
  onRoleChosen: (Int, LibraryRole) -> Unit,
  modifier: Modifier = Modifier,
) {
  if (libraries.isEmpty()) return
  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm),
  ) {
    Text(text = LIBRARIES_TITLE, style = MaterialTheme.typography.titleMedium)
    Text(
      text = LIBRARIES_SUMMARY,
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    libraries.forEach { LibraryTagCard(library = it, onRoleChosen = onRoleChosen) }
    MoreAbout(about = LIBRARIES_TITLE, text = LIBRARIES_EXPLANATION)
  }
}
