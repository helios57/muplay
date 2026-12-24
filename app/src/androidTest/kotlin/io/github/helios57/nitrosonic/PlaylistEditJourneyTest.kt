package io.github.helios57.nitrosonic

import android.Manifest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.github.helios57.nitrosonic.designsystem.component.ALL_SONGS_MENU_LABEL
import io.github.helios57.nitrosonic.designsystem.component.SONG_MENU_LABEL
import io.github.helios57.nitrosonic.model.AlbumListType
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import io.github.helios57.nitrosonic.network.SubsonicClient
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A playlist made on the phone, filled, renamed, thinned out and deleted, each time asking the server
 * itself what it has now. A screen that shows its own copy would look the same either way.
 *
 * The seeded server has no playlists and other suites count on that, so the ones this makes carry
 * [MARK] in their names and are taken away before and after, whatever happens in between.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistEditJourneyTest {

  @get:Rule(order = 0)
  val notificationPermission: GrantPermissionRule =
    GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)

  @get:Rule(order = 1)
  val composeRule = createAndroidComposeRule<MainActivity>()

  private val server = SubsonicClient(SubsonicCredentials(SERVER_URL, USERNAME, PASSWORD))

  @Before
  fun noneOfOursAreLeftFromBefore() = deleteOurs()

  @After
  fun leaveTheServerAsItWas() = deleteOurs()

  @Test
  fun aPlaylistIsMadeFromASongFilledRenamedThinnedOutAndDeleted() {
    composeRule.reachLibraryScreen()
    openTheAlbum()

    // ---- Made from a song's menu -----------------------------------------------------------------
    composeRule.onAllNodesWithContentDescription(SONG_MENU_LABEL).onFirst().performClick()
    composeRule.onNodeWithText(ADD_TO_PLAYLIST).performClick()
    awaitText(NEW_PLAYLIST)
    composeRule.onNodeWithText(NEW_PLAYLIST).performClick()
    composeRule.onNode(hasSetTextAction()).performTextInput(FIRST_NAME)
    composeRule.onNodeWithText(CREATE).performClick()
    awaitText("Created $FIRST_NAME")
    val album = songsOnTheServer("Test Album")
    assertThat(ours()).containsExactly(FIRST_NAME to listOf(album.first()))

    // ---- A whole album added to it ----------------------------------------------------------------
    // The first song is in it already. It is asked about and left out, rather than doubled.
    composeRule.onNodeWithContentDescription(ALL_SONGS_MENU_LABEL).performClick()
    composeRule.onNodeWithText(ADD_ALL_TO_PLAYLIST).performClick()
    awaitText(FIRST_NAME)
    composeRule.onNodeWithText(FIRST_NAME).performClick()
    awaitText("Added ${album.size - 1} songs to $FIRST_NAME")
    assertThat(ours()).containsExactly(FIRST_NAME to album)

    // ---- Opened and renamed -----------------------------------------------------------------------
    composeRule.onNodeWithText(PLAYLISTS_TAB).performClick()
    awaitText(FIRST_NAME)
    composeRule.onNodeWithText(FIRST_NAME).performClick()
    awaitText(PLAY)
    playlistMenu(RENAME)
    composeRule.onNode(hasSetTextAction()).performTextReplacement(OTHER_NAME)
    composeRule.onNodeWithText(SAVE).performClick()
    awaitText("Renamed to $OTHER_NAME")
    awaitText(OTHER_NAME)
    assertThat(ours()).containsExactly(OTHER_NAME to album)

    // ---- One song taken out ----------------------------------------------------------------------
    composeRule.onAllNodesWithContentDescription(SONG_MENU_LABEL)[1].performClick()
    composeRule.onNodeWithText(REMOVE_FROM_PLAYLIST).performClick()
    awaitText("Removed ${album[1]} from $OTHER_NAME")
    composeRule.waitUntil("the song to be gone from the page", TIMEOUT_MILLIS) {
      composeRule.onAllNodesWithContentDescription(SONG_MENU_LABEL).fetchSemanticsNodes().size == album.size - 1
    }
    assertThat(ours()).containsExactly(OTHER_NAME to (album - album[1]))

    // ---- Deleted, which leaves the page that is no longer about anything -------------------------------
    playlistMenu(DELETE_PLAYLIST)
    composeRule.onNodeWithText("Delete $OTHER_NAME?").assertIsDisplayed()
    composeRule.onNodeWithText(DELETE).performClick()
    awaitText("Deleted $OTHER_NAME")
    awaitText(NEW_PLAYLIST)
    composeRule.waitUntil("the row to be gone from the list", TIMEOUT_MILLIS) {
      composeRule.onAllNodesWithText(OTHER_NAME).fetchSemanticsNodes().isEmpty()
    }
    assertThat(ours()).isEmpty()
  }

  /** From its own tab, with nothing in it yet: the other way in, and the empty page it opens on. */
  @Test
  fun anEmptyPlaylistIsMadeOnItsOwnTabAndSaysHowItIsFilled() {
    composeRule.reachLibraryScreen()
    composeRule.onNodeWithText(PLAYLISTS_TAB).performClick()
    awaitText(NEW_PLAYLIST)

    composeRule.onNodeWithText(NEW_PLAYLIST).performClick()
    composeRule.onNode(hasSetTextAction()).performTextInput(FIRST_NAME)
    composeRule.onNodeWithText(CREATE).performClick()
    awaitText("Created $FIRST_NAME")

    awaitText(FIRST_NAME)
    composeRule.onNodeWithText(FIRST_NAME).performClick()
    awaitText("This playlist is empty. Add songs to it from the menu beside a song or an album.")
    assertThat(ours()).containsExactly(FIRST_NAME to emptyList())
  }

  /** Two episodes made with a folder in front are one folder, in which a third can be made. */
  @Test
  fun playlistsAreMadeInAFolderAndTheServerKeepsIt() {
    runBlocking { listOf("One", "Two").forEach { server.createPlaylist("$FOLDER/$it", emptyList()) } }
    composeRule.reachLibraryScreen()
    composeRule.onNodeWithText(PLAYLISTS_TAB).performClick()
    awaitText(FOLDER)
    composeRule.onNodeWithText(FOLDER).performClick()
    awaitText("Two")

    composeRule.onNodeWithText(NEW_PLAYLIST).performClick()
    composeRule.onNode(hasSetTextAction()).performTextInput("Three")
    composeRule.onNodeWithText(CREATE).performClick()
    awaitText("Three")
    assertThat(ours().map { it.first }).containsExactlyInAnyOrder("$FOLDER/One", "$FOLDER/Three", "$FOLDER/Two")

    composeRule.onNodeWithText("Two").performClick()
    awaitText("$FOLDER/Two")
    Espresso.pressBack()
    awaitText("Three")
    Espresso.pressBack()
    awaitText("3 playlists")
  }

  private fun openTheAlbum() {
    composeRule.onNodeWithText("Open").performClick()
    composeRule.waitUntil("the album's tracks to be listed", TIMEOUT_MILLIS) {
      composeRule.onAllNodesWithContentDescription(SONG_MENU_LABEL).fetchSemanticsNodes().isNotEmpty()
    }
  }

  private fun playlistMenu(item: String) {
    composeRule.onNodeWithContentDescription(ALL_SONGS_MENU_LABEL).performClick()
    composeRule.onNodeWithText(item).performClick()
  }

  /** What the server has of ours: each name, with the titles in it in their order. */
  private fun ours(): List<Pair<String, List<String>>> = runBlocking {
    server.getPlaylists().filter { MARK in it.name }.map { playlist ->
      playlist.name to server.getPlaylist(playlist.id, MUSIC_LIBRARY_ID).songs.map { it.title }
    }
  }

  private fun songsOnTheServer(album: String): List<String> = runBlocking {
    val found = server.getAlbumList2(MUSIC_LIBRARY_ID, AlbumListType.ALPHABETICAL_BY_NAME, size = 50, offset = 0)
      .single { it.name == album }
    server.getAlbum(found.id, MUSIC_LIBRARY_ID).songs.map { it.title }
  }

  private fun deleteOurs() = runBlocking {
    server.getPlaylists().filter { MARK in it.name }.forEach { server.deletePlaylist(it.id) }
  }

  /** Waits for [text], and says what there was instead if it does not come. */
  private fun awaitText(text: String) {
    runCatching {
      composeRule.waitUntil(TIMEOUT_MILLIS) {
        composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
      }
    }.onFailure { timeout ->
      val shown = composeRule.onAllNodes(
        SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
      ).fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
      throw AssertionError("\"$text\" did not appear. On screen: ${shown.map { it.text }}", timeout)
    }
  }

  private companion object {
    const val MARK = "(journey)"
    const val FIRST_NAME = "Road trip $MARK"
    const val FOLDER = "Series $MARK"
    const val OTHER_NAME = "Slow Sunday $MARK"

    const val PLAYLISTS_TAB = "Playlists"
    const val ADD_TO_PLAYLIST = "Add to playlist"
    const val ADD_ALL_TO_PLAYLIST = "Add all to playlist"
    const val NEW_PLAYLIST = "New playlist"
    const val CREATE = "Create"
    const val PLAY = "Play"
    const val RENAME = "Rename playlist"
    const val SAVE = "Save"
    const val REMOVE_FROM_PLAYLIST = "Remove from this playlist"
    const val DELETE_PLAYLIST = "Delete playlist"
    const val DELETE = "Delete"

    const val MUSIC_LIBRARY_ID = 1
    const val TIMEOUT_MILLIS = 15_000L
  }
}
