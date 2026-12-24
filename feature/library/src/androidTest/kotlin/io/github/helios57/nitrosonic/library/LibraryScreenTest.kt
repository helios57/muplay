package io.github.helios57.nitrosonic.library

import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.database.AlbumSort
import io.github.helios57.nitrosonic.database.SyncFailure
import io.github.helios57.nitrosonic.database.SyncProgress
import io.github.helios57.nitrosonic.designsystem.component.ADD_TO_PLAYLIST_LABEL
import io.github.helios57.nitrosonic.designsystem.component.ADD_TO_QUEUE_LABEL
import io.github.helios57.nitrosonic.designsystem.component.FAST_SCROLL_BAR_TAG
import io.github.helios57.nitrosonic.designsystem.component.PLAY_NEXT_LABEL
import io.github.helios57.nitrosonic.designsystem.component.SONG_MENU_LABEL
import io.github.helios57.nitrosonic.model.Album
import io.github.helios57.nitrosonic.model.Artist
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.MusicLibrary
import io.github.helios57.nitrosonic.model.Song
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The browse screen, composed for real against a [LibraryUiState] built by hand.
 *
 * Everything this screen *decides* is already held on the fast tier by `LibraryUiStateTest`, and
 * `:app`'s eight journeys already drive the whole screen against the real container. This class
 * exists for the three things **neither of those can reach**, and the reason is the fixture corpus
 * rather than the tests:
 *
 * - The A-Z rail. [io.github.helios57.nitrosonic.designsystem.component.FastScrollBar] refuses to draw
 *   over fewer than `FAST_SCROLL_MIN_ITEMS` = 20 rows -- correctly, because a bar laid over a list
 *   you can already see is furniture. The shared CI Navidrome's music library holds **one album**,
 *   so no `:app` journey can drag a rail that is not there, and none ever will. A shelf built by
 *   hand can.
 * - The two per-row queue actions on a shuffled track. `ScopedShuffleJourneyTest` stands on that
 *   shelf and taps the rows, but nothing in `:app` opens their overflow menu.
 *
 * All three measured **0.00 LINE** from 2026-09-06 until this file existed, which is what
 * `:feature:library`'s nested-class floor in the root `build.gradle.kts` records.
 *
 * The two queue tests use a **two**-album shelf on purpose: at twenty the A-Z rail draws itself
 * over the right-hand edge of every row, which is where `SongMenuButton` lives, and the tap under
 * test would land on the rail instead of on the button it names.
 */
@RunWith(AndroidJUnit4::class)
class LibraryScreenTest {

  @get:Rule
  val composeRule = createComposeRule()

  private val actions = mutableListOf<String>()

  /** The song the player has. */
  private var playing: String? = null

  @Test
  fun playNextOnAShuffledRowQueuesThatRowsOwnIndex() {
    show(albums = shelfOf(2), shuffled = shuffleOf(3))

    openQueueMenuOnShuffledRow(1)
    composeRule.onNodeWithText(PLAY_NEXT_LABEL).performClick()

    assertThat(actions).containsExactly("playNext(1)")
  }

  @Test
  fun addToQueueOnAShuffledRowQueuesThatRowsOwnIndex() {
    show(albums = shelfOf(2), shuffled = shuffleOf(3))

    openQueueMenuOnShuffledRow(2)
    composeRule.onNodeWithText(ADD_TO_QUEUE_LABEL).performClick()

    assertThat(actions).containsExactly("addToQueue(2)")
  }

  /**
   * Neither of the two above proves the row is queued rather than *played*, which is the whole
   * point of the control -- a menu wired to the row's own `onClick` would satisfy both.
   */
  @Test
  fun queueingAShuffledRowDoesNotAlsoStartIt() {
    show(albums = shelfOf(2), shuffled = shuffleOf(3))

    openQueueMenuOnShuffledRow(0)
    composeRule.onNodeWithText(ADD_TO_QUEUE_LABEL).performClick()

    assertThat(actions).doesNotContain("play(0)")
  }

  /**
   * The rail moves the list, in both directions, and it is asserted as a *scroll* rather than as a
   * callback that fired: `X Album` is the twenty-fourth row of a `LazyColumn` and is not composed
   * at all until something scrolls to it, so its appearing is the jump having happened.
   *
   * Touching the foot of the rail rather than dragging it: down and drag are the same code path
   * inside the bar (a tap is a drag that did not move), and a `down`/`up` pair is deterministic
   * where a swipe's final interpolated position is not.
   */
  @Test
  fun tappingTheFootOfTheAZRailScrollsToTheEndOfTheShelfAndTheHeadScrollsBack() {
    show(albums = shelfOf(SHELF_WITH_A_RAIL), shuffled = emptyList())

    composeRule.onNodeWithText(albumName(SHELF_WITH_A_RAIL - 1)).assertDoesNotExist()

    composeRule.onNodeWithTag(FAST_SCROLL_BAR_TAG).performTouchInput { down(bottomCenter); up() }
    awaitAlbum(SHELF_WITH_A_RAIL - 1)

    composeRule.onNodeWithTag(FAST_SCROLL_BAR_TAG).performTouchInput { down(topCenter); up() }
    awaitAlbum(0)
  }

  /** A shelf too short for a rail does not get one, which is the other half of the same promise. */
  @Test
  fun aShelfTooShortForARailDoesNotGetOne() {
    show(albums = shelfOf(2), shuffled = emptyList())

    composeRule.onNodeWithTag(FAST_SCROLL_BAR_TAG).assertDoesNotExist()
  }

  /**
   * The four empty states, which this screen's own KDoc exists to keep apart and which **no `:app`
   * journey can render**: reaching the browse screen at all requires tagged libraries, so
   * `NoLibraries` is unreachable there; the CI container's library is never empty, never failing
   * and -- by the time a journey has finished setup and synced -- almost never still scanning.
   *
   * That last one is not a hypothetical. `SyncingMessage` and its call site were covered by a race:
   * a journey that happened to look while the first sync was in flight. Measured 2026-09-09, one
   * `:app` run caught it and the next did not, moving `LibraryScreenKt` from 182/193 to 171/193 --
   * a floor going red with nothing changed. Rendering the state from a hand-built `LibraryUiState`
   * is what takes the timing out of it.
   */
  @Test
  fun aSyncStillRunningGetsACountingSentenceAndABarThatShowsHowFar() {
    show(albums = emptyList(), shuffled = emptyList(), emptyReason = syncing(SyncProgress.Reading(done = 37, total = 412)))

    composeRule.onNodeWithText("37 of 412 albums", substring = true).assertIsDisplayed()
    composeRule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo(37f / 412f, 0f..1f))).assertIsDisplayed()
  }

  /**
   * The other arm of the same `if`, and the one that must not invent a number: `Listing` has no
   * denominator to offer, so the bar is indeterminate rather than sitting at zero -- which is what
   * a hung sync looks like.
   */
  @Test
  fun aSyncThatCannotCountItselfYetGetsAnIndeterminateBarRatherThanZero() {
    show(albums = emptyList(), shuffled = emptyList(), emptyReason = syncing(SyncProgress.Listing(found = 12)))

    composeRule.onNodeWithText("12 albums so far", substring = true).assertIsDisplayed()
    composeRule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertIsDisplayed()
  }

  /** A sync that failed names its cause. The expensive case: a wrong URL used to read as "no music". */
  @Test
  fun aSyncThatFailedNamesTheCauseRatherThanSayingTheLibraryIsEmpty() {
    show(albums = emptyList(), shuffled = emptyList(), emptyReason = LibraryEmptyReason.SyncFailed(SyncFailure.Unreachable))

    composeRule.onNodeWithText("Nothing here yet.").assertDoesNotExist()
    composeRule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertDoesNotExist()
  }

  /** And a library that really is empty says so, with no bar -- it is an answer, not a wait. */
  @Test
  fun aLibraryThatReallyIsEmptySaysSoWithNoProgressBar() {
    show(albums = emptyList(), shuffled = emptyList(), emptyReason = LibraryEmptyReason.Empty)

    composeRule.onNodeWithText("Nothing here yet.").assertIsDisplayed()
    composeRule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertDoesNotExist()
  }

  /**
   * `NoLibraries` is not an empty [LibraryUiState.Content]: the fix is finishing setup, not waiting
   * for a sync, and the sentence has to say which.
   */
  @Test
  fun noLibrariesAtAllSendsTheUserBackToSetupRatherThanReportingAnEmptyLibrary() {
    composeRule.setContent { screen(LibraryUiState.NoLibraries) }

    composeRule.onNodeWithText("Finish setup", substring = true).assertIsDisplayed()
    composeRule.onNodeWithText("Nothing here yet.").assertDoesNotExist()
  }

  /**
   * The scoping warning. Unreachable from `:app` **because the scoping works** --
   * `ScopedShuffleJourneyTest` exists to prove nothing is ever discarded -- so the one line that
   * tells a user why a shuffle came back short has never been drawn anywhere.
   */
  @Test
  fun aShuffleThatDroppedTracksOutsideTheLibrarySaysHowMany() {
    composeRule.setContent {
      screen(
        content(albums = shelfOf(2), shuffled = shuffleOf(3), emptyReason = null)
          .copy(discardedOutOfScope = 4),
      )
    }

    composeRule.onNodeWithText("4 $OUT_OF_SCOPE_SUFFIX").assertIsDisplayed()
  }

  // ---- A search ---------------------------------------------------------------------------------
  //
  // The container cannot fill these sections: its one artist and one album leave nothing to fold.

  /** The reported defect was that a title found nothing. Here it is a row, and the row is itself. */
  @Test
  fun aFoundSongPlaysAndQueuesByItsOwnIndex() {
    showSearch(songs = shuffleOf(3))

    composeRule.onNodeWithText("Shuffled Track 1").performClick()
    composeRule.onAllNodesWithContentDescription(SONG_MENU_LABEL)[2].performClick()
    composeRule.onNodeWithText(PLAY_NEXT_LABEL).performClick()
    composeRule.onAllNodesWithContentDescription(SONG_MENU_LABEL)[0].performClick()
    composeRule.onNodeWithText(ADD_TO_QUEUE_LABEL).performClick()

    assertThat(actions).containsExactly("playFound(1)", "playFoundNext(2)", "queueFound(0)")
  }

  /** Two songs may share a title, so the row has to say which this one is. */
  @Test
  fun aFoundSongNamesItsArtistAndItsAlbum() {
    showSearch(songs = shuffleOf(1))

    composeRule.onNodeWithText("Fixture Artist · A Album").assertIsDisplayed()
  }

  /** What is being looked for goes directly under the box, not under the whole library's controls. */
  @Test
  fun aSearchPutsItsResultsWhereTheLibraryControlsWere() {
    showSearch(songs = shuffleOf(1), shuffled = shuffleOf(2))

    composeRule.onNodeWithText("Shuffle this library").assertDoesNotExist()
    composeRule.onNodeWithContentDescription("Refresh library").assertDoesNotExist()
    composeRule.onNodeWithText("Shuffled").assertDoesNotExist()
    composeRule.onNodeWithText(FOUND_SONGS_HEADING).assertIsDisplayed()
  }

  /** Fifty songs *by* an artist must not hide the artist; and none of them may be unreachable. */
  @Test
  fun manySongsAndArtistsAreFoldedUntilAskedFor() {
    showSearch(songs = shuffleOf(FOUND_ROWS + 2), artists = artistsOf(FOUND_ROWS + 1), albums = shelfOf(1))

    composeRule.onNodeWithText("Shuffled Track ${FOUND_ROWS - 1}").assertExists()
    composeRule.onNodeWithText("Shuffled Track $FOUND_ROWS").assertDoesNotExist()
    composeRule.onNodeWithText(moreSongsLabel(2)).performClick()
    scrollTo("Shuffled Track ${FOUND_ROWS + 1}")
    composeRule.onNodeWithText(moreSongsLabel(2)).assertDoesNotExist()

    scrollTo(moreArtistsLabel(1))
    composeRule.onNodeWithText("Artist $FOUND_ROWS").assertDoesNotExist()
    composeRule.onNodeWithText(moreArtistsLabel(1)).performClick()
    scrollTo("Artist $FOUND_ROWS")
    scrollTo("A Album")
  }

  /** With nothing below them there is nothing to hide, and a button would only be in the way. */
  @Test
  fun theOnlyThingFoundIsNotFolded() {
    showSearch(songs = shuffleOf(FOUND_ROWS + 1))

    scrollTo("Shuffled Track $FOUND_ROWS")
    composeRule.onNodeWithText(moreSongsLabel(1)).assertDoesNotExist()
  }

  @Test
  fun aFoundArtistIsOpenedByItsOwnRow() {
    showSearch(artists = artistsOf(2))

    composeRule.onNodeWithText("Artist 1").performClick()

    assertThat(actions).containsExactly("artist(artist-1)")
  }

  /** The system's back means the same as the cross in the box, rather than leaving the app. */
  @Test
  fun aSearchIsLeftByItsCrossAndByGoingBack() {
    showSearch(songs = shuffleOf(1))

    composeRule.onNodeWithContentDescription(CLEAR_SEARCH_LABEL).performClick()
    composeRule.waitForIdle()
    Espresso.pressBack()
    composeRule.waitForIdle()

    assertThat(actions).containsExactly("query()", "query()")
  }

  // ---- The whole library ------------------------------------------------------------------------

  @Test
  fun theLibraryIsShuffledAndRefreshedByItsOwnButtons() {
    show(albums = shelfOf(1), shuffled = emptyList())

    composeRule.onNodeWithText("Shuffle this library").performClick()
    composeRule.onNodeWithContentDescription("Refresh library").performClick()

    assertThat(actions).containsExactly("shuffle", "refresh")
    // With nothing typed there is nothing to clear.
    composeRule.onNodeWithContentDescription(CLEAR_SEARCH_LABEL).assertDoesNotExist()
  }

  @Test
  fun theSortButtonSaysTheOrderAndItsMenuChangesIt() {
    show(albums = shelfOf(1), shuffled = emptyList())

    composeRule.onNodeWithContentDescription(sortedByLabel(AlbumSort.NAME)).performClick()
    composeRule.onNodeWithText(AlbumSort.NAME.label()).assertIsSelected()
    composeRule.onNodeWithText(AlbumSort.ARTIST.label()).assertIsNotSelected()
    composeRule.onNodeWithText(AlbumSort.RECENTLY_ADDED.label()).performClick()

    assertThat(actions).containsExactly("sort(RECENTLY_ADDED)")
    composeRule.onNodeWithText(AlbumSort.ARTIST.label()).assertDoesNotExist()
  }

  /** By date, the letters would stand for nothing: `A` is wherever it was added. */
  @Test
  fun aShelfInTheOrderItWasAddedInGetsNoRail() {
    composeRule.setContent {
      screen(
        content(shelfOf(SHELF_WITH_A_RAIL), shuffled = emptyList(), emptyReason = null)
          .copy(sort = AlbumSort.RECENTLY_ADDED),
      )
    }

    composeRule.onNodeWithText("A Album").assertIsDisplayed()
    composeRule.onNodeWithTag(FAST_SCROLL_BAR_TAG).assertDoesNotExist()
  }

  @Test
  fun anAlbumOpensByItsOwnRow() {
    show(albums = shelfOf(2), shuffled = emptyList())

    composeRule.onNodeWithText("B Album").performClick()

    assertThat(actions).containsExactly("album(album-1)")
  }

  @Test
  fun aSongInAListCanBePutInAPlaylistAndTheOnePlayingIsMarked() {
    playing = "song-1"
    show(albums = shelfOf(1), shuffled = shuffleOf(3))

    composeRule.onAllNodesWithContentDescription(PLAYING_NOW_LABEL).assertCountEquals(1)
    composeRule.onNode(hasContentDescription(PLAYING_NOW_LABEL) and hasText("Shuffled Track 1")).assertIsDisplayed()
    openQueueMenuOnShuffledRow(2)
    composeRule.onNodeWithText(ADD_TO_PLAYLIST_LABEL).performClick()

    assertThat(actions).containsExactly("toPlaylist(song-2)")
  }

  /** The rail indexes an alphabetical shelf. Search results are in order of how well they match. */
  @Test
  fun searchResultsGetNoRailHoweverManyThereAre() {
    showSearch(albums = shelfOf(SHELF_WITH_A_RAIL))

    composeRule.onNodeWithText("A Album").assertIsDisplayed()
    composeRule.onNodeWithTag(FAST_SCROLL_BAR_TAG).assertDoesNotExist()
  }

  private fun showSearch(
    songs: List<Song> = emptyList(),
    artists: List<Artist> = emptyList(),
    albums: List<Album> = emptyList(),
    shuffled: List<Song> = emptyList(),
  ) {
    composeRule.setContent { screen(searchFor(songs, artists, albums).copy(shuffled = shuffled)) }
  }

  private fun searchFor(
    songs: List<Song> = emptyList(),
    artists: List<Artist> = emptyList(),
    albums: List<Album> = emptyList(),
  ) = content(albums, shuffled = emptyList(), emptyReason = null)
    .copy(query = "something", found = FoundRows(songs, artists))

  private fun scrollTo(text: String) {
    composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))
    composeRule.onNodeWithText(text).assertIsDisplayed()
  }

  private fun artistsOf(count: Int): List<Artist> = List(count) { index ->
    Artist(id = "artist-$index", libraryId = 1, name = "Artist $index", coverArtId = null, albumCount = index)
  }

  private fun syncing(progress: SyncProgress) = LibraryEmptyReason.Syncing(progress)

  private fun openQueueMenuOnShuffledRow(index: Int) {
    composeRule.onAllNodesWithContentDescription(SONG_MENU_LABEL)[index].performClick()
  }

  /**
   * `waitUntil` reports nothing but "condition still not satisfied after N ms", so the timeout is
   * caught and re-raised as the assertion it was -- the shape CLAUDE.md records, rethrow included,
   * so a row that arrives between the two reads does not turn a red into a green.
   */
  private fun awaitAlbum(index: Int) {
    val name = albumName(index)
    try {
      composeRule.waitUntil(SCROLL_TIMEOUT_MILLIS) {
        composeRule.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty()
      }
    } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
      assertThat(composeRule.onAllNodesWithText(name).fetchSemanticsNodes())
        .describedAs("the rail should have scrolled %s into view", name)
        .isNotEmpty()
      throw timeout
    }
    composeRule.onNodeWithText(name).assertIsDisplayed()
  }

  private fun show(
    albums: List<Album>,
    shuffled: List<Song>,
    emptyReason: LibraryEmptyReason? = null,
  ) {
    composeRule.setContent { screen(content(albums, shuffled, emptyReason)) }
  }

  private fun content(
    albums: List<Album>,
    shuffled: List<Song>,
    emptyReason: LibraryEmptyReason?,
  ) = LibraryUiState.Content(
    libraries = listOf(MusicLibrary(id = 1, name = "Music", role = LibraryRole.MUSIC)),
    selectedLibraryId = 1,
    query = "",
    albums = albums,
    sort = AlbumSort.NAME,
    found = null,
    shuffled = shuffled,
    discardedOutOfScope = 0,
    syncMessage = null,
    emptyReason = emptyReason,
  )

  @Composable
  private fun screen(uiState: LibraryUiState) {
    LibraryScreen(
      uiState = uiState,
      playingSongId = playing,
      actions = LibraryActions(
        onLibrarySelected = { actions += "library($it)" },
        onQueryChanged = { actions += "query($it)" },
        onShuffle = { actions += "shuffle" },
        onRefresh = { actions += "refresh" },
        onSort = { actions += "sort($it)" },
        onAlbumClick = { actions += "album($it)" },
        onArtistClick = { actions += "artist(${it.id})" },
        shuffled = SongActions(
          onClick = { actions += "play($it)" },
          onPlayNext = { actions += "playNext($it)" },
          onAddToQueue = { actions += "addToQueue($it)" },
          onAddToPlaylist = { actions += "toPlaylist(${it.id})" },
        ),
        found = SongActions(
          onClick = { actions += "playFound($it)" },
          onPlayNext = { actions += "playFoundNext($it)" },
          onAddToQueue = { actions += "queueFound($it)" },
          onAddToPlaylist = { actions += "foundToPlaylist(${it.id})" },
        ),
      ),
      // Not null, and not a real URL. A null `coverArtId` would take `CoverArtImage`'s placeholder
      // branch, which no server this app talks to can produce -- Navidrome synthesises a cover id
      // for every album -- and would quietly move a floor whose comment records that branch as
      // unreachable. An empty URL leaves Coil in exactly the state the journeys leave it in.
      coverArtUrl = { _, _ -> "" },
    )
  }

  private fun shelfOf(count: Int): List<Album> = List(count) { index ->
    Album(
      id = "album-$index",
      libraryId = 1,
      name = albumName(index),
      artistId = null,
      artistName = "Fixture Artist",
      coverArtId = "cover-$index",
      songCount = 1,
      durationSeconds = 60,
    )
  }

  private fun shuffleOf(count: Int): List<Song> = List(count) { index ->
    Song(
      id = "song-$index",
      libraryId = 1,
      title = "Shuffled Track $index",
      albumId = "album-0",
      albumName = albumName(0),
      artistId = null,
      artistName = "Fixture Artist",
      trackNumber = null,
      discNumber = null,
      durationSeconds = 60,
      suffix = "mp3",
      coverArtId = null,
    )
  }

  /**
   * One album per letter, ascending, because that is the only shape a rail draws over: distinct
   * first letters in the list's own order. `A Album`, `B Album`, … `X Album`.
   */
  private fun albumName(index: Int): String = "${'A' + index} Album"
}

/** Twenty-four, four clear of `FAST_SCROLL_MIN_ITEMS`, and inside the letters `A`..`X`. */
private const val SHELF_WITH_A_RAIL = 24

private const val SCROLL_TIMEOUT_MILLIS = 5_000L
