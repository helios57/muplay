package io.github.helios57.nitrosonic.library

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.designsystem.component.ADD_ALL_TO_PLAYLIST_LABEL
import io.github.helios57.nitrosonic.designsystem.component.ADD_ALL_TO_QUEUE_LABEL
import io.github.helios57.nitrosonic.designsystem.component.ALL_SONGS_MENU_LABEL
import io.github.helios57.nitrosonic.designsystem.component.BACK_LABEL
import io.github.helios57.nitrosonic.designsystem.component.PLAY_ALL_NEXT_LABEL
import io.github.helios57.nitrosonic.model.Album
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** An artist's page. The seeded library has one artist with one album, so the lists are made here. */
@RunWith(AndroidJUnit4::class)
class ArtistContentTest {

  @get:Rule
  val composeRule = createComposeRule()

  private val actions = mutableListOf<String>()

  @Test
  fun theirOwnAlbumsAndTheOnesTheyAppearOnAreToldApart() {
    show(PAGE)

    composeRule.onNodeWithText("Abba").assertIsDisplayed()
    composeRule.onNodeWithText(ARTIST_ALBUMS_HEADING).assertIsDisplayed()
    composeRule.onNodeWithText("1976 · 10 tracks · 38 min").assertIsDisplayed()
    composeRule.onNodeWithText(APPEARS_ON_HEADING).assertIsDisplayed()
    // On somebody else's album the name that is missing from the page is whose it is.
    composeRule.onNodeWithText("Various · 1980").assertIsDisplayed()
  }

  @Test
  fun aHeadingWithNothingUnderItIsNotThere() {
    show(PAGE.copy(appearsOn = emptyList()))

    composeRule.onNodeWithText(ARTIST_ALBUMS_HEADING).assertIsDisplayed()
    composeRule.onNodeWithText(APPEARS_ON_HEADING).assertDoesNotExist()
  }

  @Test
  fun eachRowOpensItsOwnAlbum() {
    show(PAGE)

    composeRule.onNodeWithText("Arrival").performClick()
    composeRule.onNodeWithText("Pop Hits").performClick()

    assertThat(actions).containsExactly("album(arrival)", "album(hits)")
  }

  @Test
  fun everythingOfTheirsIsPlayedQueuedAndPutInAPlaylist() {
    show(PAGE)

    composeRule.onNodeWithText(PLAY_ALL_LABEL).performClick()
    composeRule.onNodeWithText(SHUFFLE_ALL_LABEL).performClick()
    listOf(PLAY_ALL_NEXT_LABEL, ADD_ALL_TO_QUEUE_LABEL, ADD_ALL_TO_PLAYLIST_LABEL).forEach { label ->
      composeRule.onNodeWithContentDescription(ALL_SONGS_MENU_LABEL).performClick()
      composeRule.onNodeWithText(label).performClick()
    }
    composeRule.onNodeWithContentDescription(BACK_LABEL).performClick()

    assertThat(actions)
      .containsExactly("play", "shuffle", "playAllNext", "addAllToQueue", "toPlaylist", "back")
  }

  /** A book is opened as one, and is neither shuffled nor queued. */
  @Test
  fun theWriterOfABookHasBooksToOpenAndNothingToShuffle() {
    show(PAGE.copy(isBooks = true, appearsOn = emptyList()))

    composeRule.onNodeWithText(ARTIST_BOOKS_HEADING).assertIsDisplayed()
    composeRule.onNodeWithText(SHUFFLE_ALL_LABEL).assertDoesNotExist()
    composeRule.onNodeWithContentDescription(ALL_SONGS_MENU_LABEL).assertDoesNotExist()
    composeRule.onNodeWithText("Arrival").performClick()

    assertThat(actions).containsExactly("book(arrival)")
  }

  @Test
  fun anArtistThatIsGoneSaysSoAndCanBeLeft() {
    show(ArtistUiState.NotFound)

    composeRule.onNodeWithText(ARTIST_NOT_FOUND_LABEL).assertIsDisplayed()
    composeRule.onNodeWithContentDescription(BACK_LABEL).performClick()

    assertThat(actions).containsExactly("back")
  }

  @Test
  fun anArtistStillBeingReadSaysSo() {
    show(ArtistUiState.Loading)

    composeRule.onNodeWithText(ARTIST_LOADING_LABEL).assertIsDisplayed()
    composeRule.onNodeWithText(ARTIST_NOT_FOUND_LABEL).assertDoesNotExist()
  }

  private fun show(state: ArtistUiState) {
    composeRule.setContent {
      ArtistContent(
        uiState = state,
        coverArtUrl = { _, _ -> error("no cover in this fixture") },
        actions = ArtistActions(
          onBack = { actions += "back" },
          onOpenAlbum = { actions += "album($it)" },
          onOpenBook = { actions += "book($it)" },
          onPlay = { actions += "play" },
          onShuffle = { actions += "shuffle" },
          onPlayAllNext = { actions += "playAllNext" },
          onAddAllToQueue = { actions += "addAllToQueue" },
          onAddAllToPlaylist = { actions += "toPlaylist" },
        ),
      )
    }
  }

  private companion object {
    val ARRIVAL = Album("arrival", 1, "Arrival", "abba", "Abba", null, 10, 2_280, year = 1976)
    val HITS = Album("hits", 1, "Pop Hits", "various", "Various", null, 20, 4_000, year = 1980)
    val PAGE = ArtistUiState.Content(
      libraryId = 1,
      artistId = "abba",
      name = "Abba",
      albums = listOf(ARRIVAL),
      appearsOn = listOf(HITS),
      isBooks = false,
    )
  }
}
