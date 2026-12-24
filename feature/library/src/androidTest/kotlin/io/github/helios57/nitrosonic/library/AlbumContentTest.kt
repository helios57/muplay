package io.github.helios57.nitrosonic.library

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.designsystem.component.ADD_ALL_TO_PLAYLIST_LABEL
import io.github.helios57.nitrosonic.designsystem.component.ADD_ALL_TO_QUEUE_LABEL
import io.github.helios57.nitrosonic.designsystem.component.ADD_TO_PLAYLIST_LABEL
import io.github.helios57.nitrosonic.designsystem.component.ADD_TO_QUEUE_LABEL
import io.github.helios57.nitrosonic.designsystem.component.ALL_SONGS_MENU_LABEL
import io.github.helios57.nitrosonic.designsystem.component.BACK_LABEL
import io.github.helios57.nitrosonic.designsystem.component.PLAY_ALL_NEXT_LABEL
import io.github.helios57.nitrosonic.designsystem.component.PLAY_NEXT_LABEL
import io.github.helios57.nitrosonic.designsystem.component.SONG_MENU_LABEL
import io.github.helios57.nitrosonic.model.Album
import io.github.helios57.nitrosonic.model.Song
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
    composeRule.onAllNodesWithContentDescription(SONG_MENU_LABEL).assertCountEquals(SONGS.size)
  }

  @Test
  fun everyControlOfARowNamesThatRow() {
    showAlbum()

    composeRule.onNodeWithText(SONGS[1].title).performClick()
    composeRule.onAllNodesWithContentDescription(SONG_MENU_LABEL)[2].performClick()
    composeRule.onNodeWithText(PLAY_NEXT_LABEL).performClick()
    composeRule.onAllNodesWithContentDescription(SONG_MENU_LABEL)[1].performClick()
    composeRule.onNodeWithText(ADD_TO_QUEUE_LABEL).performClick()
    composeRule.onAllNodesWithContentDescription(SONG_MENU_LABEL)[0].performClick()
    composeRule.onNodeWithText(ADD_TO_PLAYLIST_LABEL).performClick()

    assertThat(actions)
      .containsExactly("play(1)", "playNext(2)", "addToQueue(1)", "toPlaylist([song-0])")
  }

  @Test
  fun theHeadersMenuTakesTheWholeAlbum() {
    showAlbum()

    composeRule.onNodeWithContentDescription(ALL_SONGS_MENU_LABEL).performClick()
    composeRule.onNodeWithText(PLAY_ALL_NEXT_LABEL).performClick()
    composeRule.onNodeWithContentDescription(ALL_SONGS_MENU_LABEL).performClick()
    composeRule.onNodeWithText(ADD_ALL_TO_QUEUE_LABEL).performClick()
    composeRule.onNodeWithContentDescription(ALL_SONGS_MENU_LABEL).performClick()
    composeRule.onNodeWithText(ADD_ALL_TO_PLAYLIST_LABEL).performClick()

    assertThat(actions)
      .containsExactly("playAllNext", "addAllToQueue", "toPlaylist([song-0, song-1, song-2])")
  }

  @Test
  fun theAlbumIsPlayedShuffledAndLeftByItsButtons() {
    showAlbum()

    composeRule.onNodeWithText(PLAY_ALL_LABEL).performClick()
    composeRule.onNodeWithText(SHUFFLE_ALL_LABEL).performClick()
    composeRule.onNodeWithContentDescription(BACK_LABEL).performClick()

    assertThat(actions).containsExactly("play(0)", "shuffle", "back")
  }

  /** While it is being read, and when it is gone: a page without a way back is a dead end. */
  @Test
  fun thereIsAWayBackFromAnAlbumThatIsNotThere() {
    show(AlbumUiState.NotFound)

    composeRule.onNodeWithContentDescription(BACK_LABEL).performClick()

    assertThat(actions).containsExactly("back")
    composeRule.onNodeWithContentDescription(ALL_SONGS_MENU_LABEL).assertDoesNotExist()
  }

  @Test
  fun theArtistOpensWhereTheServerKnowsWhoItIs() {
    show(AlbumUiState.Content(ALBUM.copy(artistId = "ar-1"), SONGS))

    composeRule.onNodeWithText(ALBUM.artistName!!).performClick()

    assertThat(actions).containsExactly("artist(1, ar-1)")
  }

  @Test
  fun anArtistWithoutAPageIsOnlyAName() {
    showAlbum()

    composeRule.onNodeWithText(ALBUM.artistName!!).assertHasNoClickAction()
  }

  @Test
  fun theTrackThatIsPlayingIsMarkedAndNoOther() {
    showAlbum()

    composeRule.onAllNodesWithContentDescription(PLAYING_NOW_LABEL).assertCountEquals(1)
    composeRule.onNode(hasContentDescription(PLAYING_NOW_LABEL) and hasText("Song B")).assertIsDisplayed()
  }

  @Test
  fun anAlbumOnTwoDiscsNamesThemAndSaysItsYearAndLength() {
    show(
      AlbumUiState.Content(
        ALBUM.copy(year = 1997),
        SONGS.mapIndexed { index, song -> song.copy(discNumber = if (index < 2) 1 else 2) },
      ),
    )

    composeRule.onNodeWithText("1997 · 3 tracks · 3 min").assertIsDisplayed()
    composeRule.onNodeWithText(discLabel(1)).assertIsDisplayed()
    composeRule.onNodeWithText(discLabel(2)).assertIsDisplayed()
  }

  private fun showAlbum() = show(AlbumUiState.Content(ALBUM, SONGS))

  private fun show(state: AlbumUiState) {
    composeRule.setContent {
      AlbumContent(
        uiState = state,
        playingSongId = "song-1",
        coverArtUrl = { _, _ -> error("no cover in this fixture") },
        actions = AlbumActions(
          onBack = { actions += "back" },
          onOpenArtist = { library, artist -> actions += "artist($library, $artist)" },
          onPlay = { actions += "play($it)" },
          onShuffle = { actions += "shuffle" },
          onPlayNext = { actions += "playNext($it)" },
          onAddToQueue = { actions += "addToQueue($it)" },
          onPlayAllNext = { actions += "playAllNext" },
          onAddAllToQueue = { actions += "addAllToQueue" },
          onAddToPlaylist = { songs -> actions += "toPlaylist(${songs.map { it.id }})" },
        ),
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
