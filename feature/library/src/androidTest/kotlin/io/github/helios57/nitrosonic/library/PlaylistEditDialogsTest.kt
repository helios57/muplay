package io.github.helios57.nitrosonic.library

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.database.StoredPlaylists
import io.github.helios57.nitrosonic.designsystem.component.ADD_TO_PLAYLIST_LABEL
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.Song
import java.io.IOException
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flowOf
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The questions about playlists, asked over a screen and answered, each with its real view model.
 *
 * What the answers do on a real server is `PlaylistEditJourneyTest`'s; here the server is one that
 * writes down what it is asked, or is not there.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistEditDialogsTest {

  @get:Rule
  val composeRule = createComposeRule()

  private val source = WritingDown()
  private val viewModel = PlaylistEditViewModel(source)

  @Test
  fun nothingIsAskedUntilSomethingIs() {
    show()

    composeRule.onNodeWithText(ADD_TO_PLAYLIST_LABEL).assertDoesNotExist()
  }

  @Test
  fun aSongGoesIntoThePlaylistThatIsTapped() {
    show()
    viewModel.askWhere(listOf(song("a")))

    composeRule.onNodeWithText("Song a").assertIsDisplayed()
    composeRule.onNodeWithText("Evenings").performClick()
    composeRule.waitForIdle()

    assertThat(source.calls).contains("add [a] to p2")
    composeRule.onNodeWithText(ADD_TO_PLAYLIST_LABEL).assertDoesNotExist()
  }

  /** Many episodes are one row until it is opened, and a new playlist lands where one is looking. */
  @Test
  fun theSheetOpensFoldersInsteadOfListingWhatIsInThem() {
    source.playlists = listOf(
      EVENINGS,
      EVENINGS.copy(id = "e1", name = "Series/1 One"),
      EVENINGS.copy(id = "e2", name = "Series/2 Two"),
    )
    show()
    viewModel.askWhere(listOf(song("a")))

    composeRule.onNodeWithText("Evenings").assertIsDisplayed()
    composeRule.onNodeWithText("2 Two", substring = true).assertDoesNotExist()
    composeRule.onNodeWithText("Series").performClick()
    composeRule.onNodeWithText("Evenings").assertDoesNotExist()
    composeRule.onNodeWithText(LEAVE_PLAYLIST_FOLDER_LABEL).performClick()
    composeRule.onNodeWithText("Evenings").assertIsDisplayed()

    composeRule.onNodeWithText("Series").performClick()
    composeRule.onNodeWithText("2 Two").performClick()
    composeRule.waitForIdle()
    assertThat(source.calls).contains("add [a] to e2")

    viewModel.askWhere(listOf(song("b")))
    composeRule.onNodeWithText("Series").performClick()
    composeRule.onNodeWithText(NEW_PLAYLIST_LABEL).performClick()
    composeRule.onNodeWithText("Series/").assertIsDisplayed()
  }

  /** From the sheet to a new one: the songs go along. */
  @Test
  fun aNewPlaylistIsNamedFromTheSheetAndBeginsWithTheSongs() {
    show()
    viewModel.askWhere(listOf(song("a"), song("b")))
    composeRule.onNodeWithText("2 songs").assertIsDisplayed()

    composeRule.onNodeWithText(NEW_PLAYLIST_LABEL).performClick()
    composeRule.onNodeWithText(CREATE_LABEL).assertIsNotEnabled()
    composeRule.onNode(hasSetTextAction()).performTextInput("Road trip")
    composeRule.onNodeWithText(CREATE_LABEL).assertIsEnabled().performClick()
    composeRule.waitForIdle()

    assertThat(source.calls).contains("create Road trip with [a, b]")
    composeRule.onNodeWithText(CREATE_LABEL).assertDoesNotExist()
  }

  @Test
  fun aNameOfSpacesIsNoneAndTheKeyboardsOwnKeySaves() {
    show()
    viewModel.askNewName(emptyList())

    composeRule.onNode(hasSetTextAction()).performTextInput("   ")
    composeRule.onNodeWithText(CREATE_LABEL).assertIsNotEnabled()
    composeRule.onNode(hasSetTextAction()).performImeAction()
    composeRule.waitForIdle()
    assertThat(source.calls).isEmpty()

    composeRule.onNode(hasSetTextAction()).performTextReplacement("Mix")
    composeRule.onNode(hasSetTextAction()).performImeAction()
    composeRule.waitForIdle()

    assertThat(source.calls).containsExactly("create Mix with []")
  }

  @Test
  fun aNewPlaylistInAFolderBeginsWithTheFolderAndNeedsANameBehindIt() {
    show()
    composeRule.runOnIdle { viewModel.askNewName(emptyList(), folder = "Series") }

    composeRule.onNodeWithText(CREATE_LABEL).assertIsNotEnabled()
    // Typed where the cursor is, which has to be behind the folder.
    composeRule.onNode(hasSetTextAction()).performTextInput("Episode 1")
    composeRule.onNodeWithText(CREATE_LABEL).performClick()

    composeRule.waitForIdle()
    assertThat(source.calls).contains("create Series/Episode 1 with []")
  }

  @Test
  fun renamingStartsFromTheNameItHas() {
    show()
    viewModel.askOtherName(MORNINGS)

    composeRule.onNodeWithText("Mornings").assertIsDisplayed()
    composeRule.onNode(hasSetTextAction()).performTextReplacement("Early mornings")
    composeRule.onNodeWithText(SAVE_NAME_LABEL).performClick()
    composeRule.waitForIdle()

    assertThat(source.calls).containsExactly("rename p1 to Early mornings")
  }

  @Test
  fun deletingAsksFirstAndCancellingDeletesNothing() {
    show()
    viewModel.askDelete(MORNINGS)

    composeRule.onNodeWithText(deleteQuestion("Mornings")).assertIsDisplayed()
    composeRule.onNodeWithText(CANCEL_LABEL).performClick()
    composeRule.waitForIdle()
    assertThat(source.calls).isEmpty()
    composeRule.onNodeWithText(DELETE_PLAYLIST_EXPLANATION).assertDoesNotExist()

    viewModel.askDelete(MORNINGS)
    composeRule.onNodeWithText(DELETE_LABEL).performClick()
    composeRule.waitForIdle()

    assertThat(source.calls).containsExactly("delete p1")
  }

  /** The name that was typed is still there to be sent again. */
  @Test
  fun aServerThatIsAwayIsSaidInTheDialogWhichKeepsTheName() {
    source.isAway = true
    show()
    viewModel.askNewName(emptyList())
    composeRule.onNode(hasSetTextAction()).performTextInput("Road trip")

    composeRule.onNodeWithText(CREATE_LABEL).performClick()

    composeRule.onNodeWithText("Could not reach the server.").assertIsDisplayed()
    composeRule.onNodeWithText("Road trip").assertIsDisplayed()
    source.isAway = false
    composeRule.onNodeWithText(CREATE_LABEL).performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithText("Road trip").assertDoesNotExist()
  }

  /**
   * A sheet that was sent away while the server is still thinking is gone, not only out of sight: one
   * that stays behind unseen takes every tap meant for the screen under it.
   */
  @Test
  fun aSheetSentAwayWhileItSavesIsGone() {
    val answer = CompletableDeferred<Unit>()
    source.answer = answer
    show()
    viewModel.askWhere(listOf(song("a")))
    composeRule.onNodeWithText("Evenings").performClick()
    composeRule.waitForIdle()
    assertThat(source.calls).contains("add [a] to p2")
    composeRule.onNodeWithText(ADD_TO_PLAYLIST_LABEL).assertIsDisplayed()

    Espresso.pressBack()
    composeRule.waitForIdle()

    composeRule.onNodeWithText(ADD_TO_PLAYLIST_LABEL).assertDoesNotExist()
    source.isAway = true
    answer.complete(Unit)
    composeRule.waitForIdle()
    composeRule.onNodeWithText(ADD_TO_PLAYLIST_LABEL).assertDoesNotExist()
  }

  private fun show() = composeRule.setContent { PlaylistEditDialogs(viewModel) }

  private fun song(id: String) =
    Song(id, 1, "Song $id", null, null, null, null, null, null, 60, "mp3", null)

  private class WritingDown : PlaylistEditSource {
    val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())

    @Volatile var isAway = false

    @Volatile var playlists = listOf(MORNINGS, EVENINGS)

    /** What an answer waits for, where a test needs the server to take its time. */
    @Volatile var answer: CompletableDeferred<Unit>? = null

    private suspend fun call(what: String) {
      calls += what
      answer?.await()
      if (isAway) throw IOException("no route to host")
    }

    override fun stored() = flowOf(StoredPlaylists(playlists, emptyMap()))
    override suspend fun username(): String? = "admin"
    override suspend fun refresh() = call("refresh")
    override suspend fun create(name: String, songs: List<Song>) = call("create $name with ${songs.map { it.id }}")
    override suspend fun add(playlist: Playlist, songs: List<Song>): Int {
      call("add ${songs.map { it.id }} to ${playlist.id}")
      return songs.size
    }
    override suspend fun removeSong(playlist: Playlist, position: Int, song: Song) = call("remove")
    override suspend fun rename(playlist: Playlist, name: String) = call("rename ${playlist.id} to $name")
    override suspend fun delete(playlist: Playlist) = call("delete ${playlist.id}")
  }

  private companion object {
    val MORNINGS = Playlist("p1", "Mornings", 2, 120, "admin", null)
    val EVENINGS = Playlist("p2", "Evenings", 3, 180, "admin", null)
  }
}
