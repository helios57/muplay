package io.github.helios57.muplay.library

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.muplay.designsystem.component.ADD_ALL_TO_QUEUE_LABEL
import io.github.helios57.muplay.designsystem.component.ADD_TO_QUEUE_LABEL
import io.github.helios57.muplay.designsystem.component.PLAY_ALL_NEXT_LABEL
import io.github.helios57.muplay.designsystem.component.PLAY_NEXT_LABEL
import io.github.helios57.muplay.designsystem.component.QUEUE_ALL_MENU_LABEL
import io.github.helios57.muplay.designsystem.component.QUEUE_MENU_LABEL
import io.github.helios57.muplay.model.Album
import io.github.helios57.muplay.model.Song
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The album screen's three states, drawn. An `:app` journey only ever meets the third, and
 * `AlbumViewModelTest` stops where the state does.
 */
@RunWith(AndroidJUnit4::class)
class AlbumContentTest {

  @get:Rule
  val composeRule = createComposeRule()

  private val actions = mutableListOf<String>()

  @Test
  fun anAlbumStillBeingReadSaysSo() {
    show(AlbumUiState.Loading)

    composeRule.onNodeWithText(ALBUM_LOADING_LABEL).assertIsDisplayed()
    composeRule.onNodeWithText(NOT_FOUND_LABEL).assertDoesNotExist()
  }

  @Test
  fun anAlbumThatIsGoneSaysSo() {
    show(AlbumUiState.NotFound)

    composeRule.onNodeWithText(NOT_FOUND_LABEL).assertIsDisplayed()
    composeRule.onNodeWithText(ALBUM_LOADING_LABEL).assertDoesNotExist()
  }

  @Test
  fun anAlbumShowsItsNameItsArtistAndEveryTrack() {
    showAlbum()

    composeRule.onNodeWithText(ALBUM.name).assertIsDisplayed()
    composeRule.onNodeWithText(ALBUM.artistName!!).assertIsDisplayed()
    SONGS.forEach { composeRule.onNodeWithText(it.title).assertExists() }
    composeRule.onAllNodesWithContentDescription(QUEUE_MENU_LABEL).assertCountEquals(SONGS.size)
  }

  @Test
  fun everyControlOfARowNamesThatRow() {
    showAlbum()

    composeRule.onNodeWithText(SONGS[1].title).performClick()
    composeRule.onAllNodesWithContentDescription(QUEUE_MENU_LABEL)[2].performClick()
    composeRule.onNodeWithText(PLAY_NEXT_LABEL).performClick()
    composeRule.onAllNodesWithContentDescription(QUEUE_MENU_LABEL)[1].performClick()
    composeRule.onNodeWithText(ADD_TO_QUEUE_LABEL).performClick()

    assertThat(actions).containsExactly("play(1)", "playNext(2)", "addToQueue(1)")
  }

  @Test
  fun theHeadersMenuTakesTheWholeAlbum() {
    showAlbum()

    composeRule.onNodeWithContentDescription(QUEUE_ALL_MENU_LABEL).performClick()
    composeRule.onNodeWithText(PLAY_ALL_NEXT_LABEL).performClick()
    composeRule.onNodeWithContentDescription(QUEUE_ALL_MENU_LABEL).performClick()
    composeRule.onNodeWithText(ADD_ALL_TO_QUEUE_LABEL).performClick()

    assertThat(actions).containsExactly("playAllNext", "addAllToQueue")
  }

  private fun showAlbum() = show(AlbumUiState.Content(ALBUM, SONGS))

  private fun show(state: AlbumUiState) {
    composeRule.setContent {
      AlbumContent(
        uiState = state,
        coverArtUrl = { _, _ -> error("no cover in this fixture") },
        onPlay = { actions += "play($it)" },
        onPlayNext = { actions += "playNext($it)" },
        onAddToQueue = { actions += "addToQueue($it)" },
        onPlayAllNext = { actions += "playAllNext" },
        onAddAllToQueue = { actions += "addAllToQueue" },
      )
    }
  }

  private companion object {
    val ALBUM = Album(
      id = "album",
      libraryId = 1,
      name = "Fixture Album",
      artistId = null,
      artistName = "Fixture Artist",
      coverArtId = null,
      songCount = 3,
      durationSeconds = 180,
    )
    val SONGS = List(3) { index ->
      Song(
        id = "song-$index",
        libraryId = 1,
        title = "Song ${'A' + index}",
        albumId = ALBUM.id,
        albumName = ALBUM.name,
        artistId = null,
        artistName = ALBUM.artistName,
        trackNumber = index + 1,
        discNumber = null,
        durationSeconds = 60,
        suffix = "mp3",
        coverArtId = null,
        path = "Fixture/$index.mp3",
      )
    }
  }
}
