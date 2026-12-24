package io.github.helios57.nitrosonic

import android.Manifest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.github.helios57.nitrosonic.designsystem.component.ALL_SONGS_MENU_LABEL
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The ways to an artist's page and the ways on from it, against the seeded library: from an album, from
 * the player and from the search, to an album, to a book and to the player.
 */
@RunWith(AndroidJUnit4::class)
class ArtistJourneyTest {

  @get:Rule(order = 0)
  val notificationPermission: GrantPermissionRule =
    GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)

  @get:Rule(order = 1)
  val composeRule = createAndroidComposeRule<MainActivity>()

  @Test
  fun anArtistIsOpenedFromAnAlbumPlayedAndOpenedAgainFromThePlayer() {
    composeRule.reachLibraryScreen()
    composeRule.onNodeWithText(OPEN).performClick()
    awaitText(MUSIC_TRACK)

    tapTheName(MUSIC_ARTIST)
    awaitText(ALBUMS_HEADING)

    // Played, which opens the player. `Previous` is only there.
    composeRule.onNodeWithText(PLAY).performClick()
    awaitPlayer()
    tapTheName(MUSIC_ARTIST)
    awaitText(ALBUMS_HEADING)

    composeRule.onNodeWithText(SHUFFLE).performClick()
    awaitPlayer()
    composeRule.pausePlayback()
    Espresso.pressBack()
    awaitText(ALBUMS_HEADING)

    // Everything of theirs, handed to the sheet that asks for a playlist.
    composeRule.onNodeWithContentDescription(ALL_SONGS_MENU_LABEL).performClick()
    composeRule.onNodeWithText(ADD_ALL_TO_PLAYLIST).performClick()
    awaitText(NEW_PLAYLIST)
    Espresso.pressBack()
    composeRule.waitUntil("the sheet to be gone", TIMEOUT_MILLIS) {
      composeRule.onAllNodesWithText(NEW_PLAYLIST).fetchSemanticsNodes().isEmpty()
    }

    composeRule.onNodeWithText(OPEN).performClick()
    awaitText(MUSIC_TRACK)
    composeRule.onNodeWithContentDescription(BACK).performClick()
    awaitText(ALBUMS_HEADING)
    // The page's own arrow, back to the album it was opened from.
    composeRule.onNodeWithContentDescription(BACK).performClick()
    awaitText(MUSIC_TRACK)
  }

  /** An author is found by the search, and the page neither plays nor shuffles books. */
  @Test
  fun anAuthorFoundBySearchingLeadsToTheirBook() {
    composeRule.reachLibraryScreen()
    composeRule.onAllNodesWithText(BOOKS_LIBRARY)[0].performClick()
    awaitText(BOOK)
    composeRule.onNodeWithText(SEARCH).performTextInput("test auth")
    composeRule.waitUntil("the author to be found", TIMEOUT_MILLIS) {
      composeRule.onAllNodes(rowOf(AUTHOR, "1 album")).fetchSemanticsNodes().isNotEmpty()
    }

    composeRule.onNode(rowOf(AUTHOR, "1 album")).performClick()
    awaitText(BOOKS_HEADING)
    composeRule.onNodeWithText(SHUFFLE).assertDoesNotExist()

    composeRule.onNodeWithText(OPEN).performClick()
    awaitText(CHAPTERS_HEADING)
  }

  /** The name as a link: a node of its own that can be tapped, unlike the same words in a row. */
  private fun tapTheName(name: String) {
    composeRule.waitUntil("$name to be a link", TIMEOUT_MILLIS) {
      composeRule.onAllNodes(rowOf(name)).fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNode(rowOf(name)).performClick()
  }

  private fun rowOf(vararg texts: String): SemanticsMatcher =
    hasClickAction() and SemanticsMatcher("says exactly ${texts.toList()}") { node ->
      node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } == texts.toList()
    }

  private fun awaitPlayer() = composeRule.waitUntil("the player to open", TIMEOUT_MILLIS) {
    composeRule.onAllNodesWithContentDescription(PREVIOUS).fetchSemanticsNodes().isNotEmpty() &&
      composeRule.onAllNodesWithContentDescription(PAUSE).fetchSemanticsNodes().isNotEmpty()
  }

  /** On the page, not on the bar below it. And alone: during a transition both screens are drawn. */
  private fun awaitText(text: String) = composeRule.waitUntil("\"$text\" to be on screen", TIMEOUT_MILLIS) {
    composeRule.onAllNodesWithText(text).notTheMiniPlayer().fetchSemanticsNodes().isNotEmpty()
  }.also { composeRule.waitForIdle() }

  private companion object {
    const val MUSIC_ARTIST = "Test Artist"
    const val MUSIC_TRACK = "Track 1"
    const val BOOKS_LIBRARY = "Audiobooks"
    const val BOOK = "Test Book"
    const val AUTHOR = "Test Author"

    const val OPEN = "Open"
    const val PLAY = "Play"
    const val SHUFFLE = "Shuffle"
    const val PREVIOUS = "Previous"
    const val PAUSE = "Pause"
    const val BACK = "Back"
    const val SEARCH = "Search this library"
    const val ALBUMS_HEADING = "Albums"
    const val BOOKS_HEADING = "Books"
    const val CHAPTERS_HEADING = "Chapters"
    const val ADD_ALL_TO_PLAYLIST = "Add all to playlist"
    const val NEW_PLAYLIST = "New playlist"

    const val TIMEOUT_MILLIS = 15_000L
  }
}
