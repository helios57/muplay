package io.github.helios57.muplay.setup

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.muplay.model.LibraryRole
import io.github.helios57.muplay.model.MusicLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibrariesSectionTest {

  @get:Rule
  val composeRule = createComposeRule()

  private val tags = FakeLibraryTags()

  private fun show() {
    val section = LibrariesSection(tags, CoroutineScope(SupervisorJob() + Dispatchers.Default))
    composeRule.setContent { section.Content(onNavigate = {}) }
  }

  @Test
  fun eachLibraryShowsWhatItIsTaggedAs() {
    show()

    composeRule.onNodeWithText("Songs").assertIsDisplayed()
    composeRule.onNodeWithText("Books").assertIsDisplayed()
    composeRule.onAllNodesWithText("Tag as Music")[SONGS].assertIsSelected()
    composeRule.onAllNodesWithText("Tag as Audiobooks")[SONGS].assertIsNotSelected()
    composeRule.onAllNodesWithText("Tag as Music")[BOOKS].assertIsSelected()
  }

  @Test
  fun aWrongTagCanBeCorrectedAndTheScreenFollowsTheStore() {
    show()

    composeRule.onAllNodesWithText("Tag as Audiobooks")[BOOKS].performClick()

    composeRule.waitUntil(TIMEOUT_MS) { tags.libraries.value[BOOKS].role == LibraryRole.AUDIOBOOKS }
    composeRule.onAllNodesWithText("Tag as Audiobooks")[BOOKS].assertIsSelected()
    composeRule.onAllNodesWithText("Tag as Music")[BOOKS].assertIsNotSelected()
    assertThat(tags.libraries.value[SONGS].role).isEqualTo(LibraryRole.MUSIC)
  }

  @Test
  fun withoutAServerThereIsNoSection() {
    tags.libraries.value = emptyList()

    show()

    composeRule.onNodeWithText(LIBRARIES_TITLE).assertDoesNotExist()
  }

  private class FakeLibraryTags : LibraryTags {
    override val libraries = MutableStateFlow(
      listOf(MusicLibrary(7, "Songs", LibraryRole.MUSIC), MusicLibrary(9, "Books", LibraryRole.MUSIC)),
    )

    override suspend fun tag(musicFolderId: Int, role: LibraryRole) {
      libraries.value = libraries.value.map { if (it.id == musicFolderId) it.copy(role = role) else it }
    }
  }

  private companion object {
    const val SONGS = 0
    const val BOOKS = 1
    const val TIMEOUT_MS = 5_000L
  }
}
