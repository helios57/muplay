package io.github.helios57.nitrosonic.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsDisplayed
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
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.database.OfflinePlaylist
import io.github.helios57.nitrosonic.database.StoredPlaylists
import io.github.helios57.nitrosonic.database.SyncFailure
import io.github.helios57.nitrosonic.designsystem.component.ADD_ALL_TO_PLAYLIST_LABEL
import io.github.helios57.nitrosonic.designsystem.component.ADD_ALL_TO_QUEUE_LABEL
import io.github.helios57.nitrosonic.designsystem.component.ADD_TO_PLAYLIST_LABEL
import io.github.helios57.nitrosonic.designsystem.component.ADD_TO_QUEUE_LABEL
import io.github.helios57.nitrosonic.designsystem.component.ALL_SONGS_MENU_LABEL
import io.github.helios57.nitrosonic.designsystem.component.BACK_LABEL
import io.github.helios57.nitrosonic.designsystem.component.FAST_SCROLL_BAR_TAG
import io.github.helios57.nitrosonic.designsystem.component.PLAY_ALL_NEXT_LABEL
import io.github.helios57.nitrosonic.designsystem.component.PLAY_NEXT_LABEL
import io.github.helios57.nitrosonic.designsystem.component.SONG_MENU_LABEL
import io.github.helios57.nitrosonic.media.DownloadActivity
import io.github.helios57.nitrosonic.media.StallCause
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.MusicLibrary
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.PlaylistWithSongs
import io.github.helios57.nitrosonic.model.Song
import java.io.IOException
import java.util.Collections
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The two playlist screens, composed against states built by hand.
 *
 * The shared CI Navidrome is seeded with **no playlists**. The one journey that makes some takes them
 * away again, so what needs many of them, or a server that is away, is here. Which state is shown when is held on the fast tier by `PlaylistsContentTest` and
 * `PlaylistViewModelsTest`; what is only visible here is that each row's callbacks carry that row's
 * own index, and that a list already on the screen stays where it was scrolled to.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistScreenTest {

  @get:Rule
  val composeRule = createComposeRule()

  private val actions = mutableListOf<String>()

  /** The song the player has. */
  private var playing: String? = null

  // ---- The list ---------------------------------------------------------------------------------

  @Test
  fun tappingAPlaylistOpensThatOne() {
    showList(content(2))

    composeRule.onNodeWithText(playlistName(1)).performClick()

    assertThat(actions).containsExactly("open(p1)")
  }

  private val episodes = content(3).copy(
    playlists = listOf("Party", "Series/Two", "Series/One").mapIndexed { i, name -> playlist(i).copy(name = name) },
  )

  @Test
  fun playlistsOfOneSeriesAreOneFolderThatOpens() {
    showList(episodes)

    composeRule.onNodeWithText("Party").assertIsDisplayed()
    composeRule.onNodeWithText("Series/One").assertDoesNotExist()
    composeRule.onNodeWithText("2 playlists").assertIsDisplayed()
    composeRule.onNodeWithText("Series").performClick()

    assertThat(actions).containsExactly("folder(Series)")
  }

  @Test
  fun insideAFolderARowOpensThePlaylistItNames() {
    composeRule.setContent { list(episodes, folder = "Series") }

    composeRule.onNodeWithText("Party").assertDoesNotExist()
    composeRule.onNodeWithText("One").performClick()

    assertThat(actions).containsExactly("open(p2)")
  }

  @Test
  fun aFolderThatHasBecomeEmptySaysSo() {
    composeRule.setContent { list(content(1), folder = "Series") }

    composeRule.onNodeWithText(EMPTY_PLAYLIST_FOLDER_LABEL).assertIsDisplayed()
  }

  @Test
  fun aKeptPlaylistSaysSoBesideItsTrackCount() {
    showList(content(1).copy(kept = mapOf("p0" to OfflinePlaylist(playlist(0), total = 2, downloaded = 2))))

    composeRule.onNodeWithText("${trackCountLabel(2)} · 2 min · $KEPT_LABEL").assertIsDisplayed()
  }

  /** The point of storing them: a server that is away costs a line of text, not the list. */
  @Test
  fun aListTheServerCouldNotConfirmIsStillTheListAndCanAskAgain() {
    showList(content(2).copy(outOfDate = SyncFailure.Unreachable))

    composeRule.onNodeWithText(OUT_OF_DATE_NOTICE).assertIsDisplayed()
    composeRule.onNodeWithText(playlistName(0)).assertIsDisplayed()
    composeRule.onNodeWithText(RETRY_LABEL).performClick()

    assertThat(actions).containsExactly("retry")
  }

  @Test
  fun onlyKeptPlaylistsAreAnnouncedAsThat() {
    showList(content(1).copy(showingKeptOnly = true))

    composeRule.onNodeWithText(KEPT_ONLY_NOTICE).assertIsDisplayed()
    composeRule.onNodeWithText(RETRY_LABEL).performClick()

    assertThat(actions).containsExactly("retry")
  }

  @Test
  fun aFailureWithNothingStoredNamesItselfAndCanAskAgain() {
    showList(PlaylistsUiState.Failed(SyncFailure.Unreachable))

    composeRule.onNodeWithText("Could not reach the server.").assertIsDisplayed()
    composeRule.onNodeWithText(NO_PLAYLISTS_LABEL).assertDoesNotExist()
    composeRule.onNodeWithText(RETRY_LABEL).performClick()

    assertThat(actions).containsExactly("retry")
  }

  @Test
  fun theLibraryChipsAreOverTheListAndSwitchIt() {
    val libraries = listOf(
      MusicLibrary(1, "Music", LibraryRole.MUSIC),
      MusicLibrary(2, "Audiobooks", LibraryRole.AUDIOBOOKS),
    )
    showList(
      content(0).copy(
        filter = LibraryFilterState(libraries, selectedLibraryId = 1),
        emptyReason = PlaylistsEmptyReason.NoneInThisLibrary,
      ),
    )

    composeRule.onNodeWithText(NO_PLAYLISTS_IN_LIBRARY_LABEL).assertIsDisplayed()
    composeRule.onNodeWithText("Audiobooks").performClick()

    assertThat(actions).containsExactly("library(2)")
  }

  @Test
  fun aNewPlaylistIsOfferedOverTheListAndWhereThereIsNone() {
    showList(content(0).copy(emptyReason = PlaylistsEmptyReason.NoneAtAll))

    composeRule.onNodeWithText(NO_PLAYLISTS_LABEL).assertIsDisplayed()
    composeRule.onNodeWithText(NEW_PLAYLIST_LABEL).performClick()

    assertThat(actions).containsExactly("new")
  }

  @Test
  fun theFootOfTheRailScrollsToTheLastPlaylist() {
    showList(content(LIST_WITH_A_RAIL))
    composeRule.onNodeWithText(playlistName(LIST_WITH_A_RAIL - 1)).assertDoesNotExist()

    composeRule.onNodeWithTag(FAST_SCROLL_BAR_TAG).performTouchInput { down(bottomCenter); up() }

    composeRule.waitUntil(SCROLL_TIMEOUT_MILLIS) {
      composeRule.onAllNodesWithText(playlistName(LIST_WITH_A_RAIL - 1)).fetchSemanticsNodes().isNotEmpty()
    }
  }

  /** The refresh finishing, seen by somebody half-way down the list. */
  @Test
  fun aNoticeArrivingOverTheListDoesNotMoveTheRowsUnderTheReader() {
    var uiState by mutableStateOf<PlaylistsUiState>(content(LIST_WITH_A_RAIL))
    composeRule.setContent { list(uiState) }
    composeRule.onNode(hasScrollToNodeAction())
      .performScrollToNode(hasText(playlistName(LIST_WITH_A_RAIL - 1)))
    val before = topOf(playlistName(LIST_WITH_A_RAIL - 1))

    uiState = content(LIST_WITH_A_RAIL).copy(outOfDate = SyncFailure.Unreachable)
    composeRule.waitForIdle()

    assertThat(topOf(playlistName(LIST_WITH_A_RAIL - 1))).isEqualTo(before)
  }

  /** The other half: at the top there is nothing to hold on to, and the notice has to be seen. */
  @Test
  fun aNoticeArrivingOverSomebodyAtTheTopIsSeen() {
    var uiState by mutableStateOf<PlaylistsUiState>(content(LIST_WITH_A_RAIL))
    composeRule.setContent { list(uiState) }
    composeRule.onNodeWithText(playlistName(0)).assertIsDisplayed()

    uiState = content(LIST_WITH_A_RAIL).copy(outOfDate = SyncFailure.Unreachable)

    composeRule.onNodeWithText(OUT_OF_DATE_NOTICE).assertIsDisplayed()
  }

  // ---- One playlist -----------------------------------------------------------------------------

  @Test
  fun aRowPlaysAndQueuesByItsOwnIndexEvenWhenASongIsInItTwice() {
    // The same song at 0 and 2, which is legitimate in a playlist and a crash in a list keyed by id.
    showPlaylist(PlaylistUiState.Content(playlist(0), listOf(song(0), song(1), song(0))))

    composeRule.onAllNodesWithText("Song 0")[1].performClick()
    composeRule.onAllNodesWithContentDescription(SONG_MENU_LABEL)[1].performClick()
    composeRule.onNodeWithText(PLAY_NEXT_LABEL).performClick()
    composeRule.onAllNodesWithContentDescription(SONG_MENU_LABEL)[2].performClick()
    composeRule.onNodeWithText(ADD_TO_QUEUE_LABEL).performClick()
    composeRule.onAllNodesWithContentDescription(SONG_MENU_LABEL)[1].performClick()
    composeRule.onNodeWithText(ADD_TO_PLAYLIST_LABEL).performClick()

    assertThat(actions).containsExactly("play(2)", "playNext(1)", "addToQueue(2)", "toPlaylist([s1])")
  }

  @Test
  fun theWholePlaylistIsShuffledAndQueuedByItsOwnControls() {
    showPlaylist(PlaylistUiState.Content(playlist(0), listOf(song(0))))

    composeRule.onNodeWithText(SHUFFLE_ALL_LABEL).performClick()
    composeRule.onNodeWithContentDescription(ALL_SONGS_MENU_LABEL).performClick()
    composeRule.onNodeWithText(PLAY_ALL_NEXT_LABEL).performClick()
    composeRule.onNodeWithContentDescription(ALL_SONGS_MENU_LABEL).performClick()
    composeRule.onNodeWithText(ADD_ALL_TO_QUEUE_LABEL).performClick()
    composeRule.onNodeWithContentDescription(ALL_SONGS_MENU_LABEL).performClick()
    composeRule.onNodeWithText(ADD_ALL_TO_PLAYLIST_LABEL).performClick()
    composeRule.onNodeWithText(PLAY_ALL_LABEL).performClick()
    composeRule.onNodeWithContentDescription(BACK_LABEL).performClick()

    assertThat(actions)
      .containsExactly("shuffle", "playAllNext", "addAllToQueue", "toPlaylist([s0])", "playAll", "back")
  }

  /** The same song twice: it is the row that was tapped that goes, and not the first of its name. */
  @Test
  fun theOwnerCanTakeASongOutRenameItAndDeleteIt() {
    showPlaylist(
      PlaylistUiState.Content(playlist(0), listOf(song(0), song(1), song(0)), canEdit = true),
    )

    composeRule.onAllNodesWithContentDescription(SONG_MENU_LABEL)[2].performClick()
    composeRule.onNodeWithText(REMOVE_FROM_PLAYLIST_LABEL).performClick()
    composeRule.onNodeWithContentDescription(ALL_SONGS_MENU_LABEL).performClick()
    composeRule.onNodeWithText(RENAME_PLAYLIST_LABEL).performClick()
    composeRule.onNodeWithContentDescription(ALL_SONGS_MENU_LABEL).performClick()
    composeRule.onNodeWithText(DELETE_PLAYLIST_LABEL).performClick()

    assertThat(actions).containsExactly("removeSong(p0, 2, s0)", "rename(p0)", "delete(p0)")
  }

  @Test
  fun somebodyElsesPlaylistOffersNoneOfThat() {
    showPlaylist(PlaylistUiState.Content(playlist(0), listOf(song(0))))

    composeRule.onNodeWithContentDescription(SONG_MENU_LABEL).performClick()
    composeRule.onNodeWithText(ADD_TO_QUEUE_LABEL).assertIsDisplayed()
    composeRule.onNodeWithText(REMOVE_FROM_PLAYLIST_LABEL).assertDoesNotExist()
    composeRule.onNodeWithText(ADD_TO_QUEUE_LABEL).performClick()
    composeRule.onNodeWithContentDescription(ALL_SONGS_MENU_LABEL).performClick()
    composeRule.onNodeWithText(ADD_ALL_TO_QUEUE_LABEL).assertIsDisplayed()
    composeRule.onNodeWithText(RENAME_PLAYLIST_LABEL).assertDoesNotExist()
    composeRule.onNodeWithText(DELETE_PLAYLIST_LABEL).assertDoesNotExist()
  }

  /** An empty one is still theirs to rename or to delete, and says how songs get into it. */
  @Test
  fun anEmptyPlaylistCanStillBeDeletedByItsOwner() {
    showPlaylist(PlaylistUiState.Content(playlist(0), emptyList(), canEdit = true))

    composeRule.onNodeWithText(EMPTY_PLAYLIST_LABEL).assertIsDisplayed()
    composeRule.onNodeWithContentDescription(ALL_SONGS_MENU_LABEL).performClick()
    composeRule.onNodeWithText(ADD_ALL_TO_QUEUE_LABEL).assertDoesNotExist()
    composeRule.onNodeWithText(DELETE_PLAYLIST_LABEL).performClick()

    assertThat(actions).containsExactly("delete(p0)")
  }

  @Test
  fun theSongThatIsPlayingIsMarked() {
    playing = "s1"
    showPlaylist(PlaylistUiState.Content(playlist(0), listOf(song(0), song(1))))

    composeRule.onNode(hasContentDescription(PLAYING_NOW_LABEL) and hasText("Song 1")).assertIsDisplayed()
  }

  @Test
  fun keepingAPlaylistIsOfferedThenPausableThenUndoable() {
    var uiState by mutableStateOf(PlaylistUiState.Content(playlist(0), listOf(song(0))))
    composeRule.setContent { playlistScreen(uiState) }
    composeRule.onNodeWithText(KEEP_OFFLINE_LABEL).performClick()

    uiState = uiState.copy(offline = OfflineStatus.Paused(done = 1, total = 2, StallCause.UNREACHABLE))
    composeRule.onNodeWithText(RETRY_LABEL).performClick()

    uiState = uiState.copy(offline = OfflineStatus.Kept)
    composeRule.onNodeWithText(KEPT_LABEL).assertIsDisplayed()
    composeRule.onNodeWithText(REMOVE_OFFLINE_LABEL).performClick()

    assertThat(actions).containsExactly("keep", "retryDownloads", "remove")
  }

  @Test
  fun aStoredPlaylistTheServerCouldNotConfirmStaysWithAWayToAskAgain() {
    showPlaylist(
      PlaylistUiState.Content(playlist(0), listOf(song(0)), outOfDate = SyncFailure.SignInRejected(40)),
    )

    composeRule.onNodeWithText("rejected your credentials", substring = true).assertIsDisplayed()
    composeRule.onNodeWithText("Song 0").assertIsDisplayed()
    composeRule.onNodeWithText(RETRY_LABEL).performClick()

    assertThat(actions).containsExactly("retry")
  }

  @Test
  fun theDownloadedCopySaysThatIsWhatItIs() {
    showPlaylist(PlaylistUiState.Content(playlist(0), emptyList(), fromKept = true))

    composeRule.onNodeWithText(KEPT_COPY_NOTICE).assertIsDisplayed()
    composeRule.onNodeWithText(EMPTY_FOREIGN_PLAYLIST_LABEL).assertIsDisplayed()
    composeRule.onNodeWithText(SHUFFLE_ALL_LABEL).assertDoesNotExist()
  }

  @Test
  fun aPlaylistThatCannotBeReadSaysWhyAndCanAskAgain() {
    showPlaylist(PlaylistUiState.Failed(SyncFailure.Unreachable))

    composeRule.onNodeWithText("Could not reach the server.").assertIsDisplayed()
    composeRule.onNodeWithText(RETRY_LABEL).performClick()
    composeRule.onNodeWithContentDescription(BACK_LABEL).performClick()

    assertThat(actions).containsExactly("retry", "back")
  }

  @Test
  fun neitherScreenClaimsToBeEmptyWhileItIsStillLoading() {
    var showList by mutableStateOf(true)
    composeRule.setContent {
      if (showList) list(PlaylistsUiState.Loading) else playlistScreen(PlaylistUiState.Loading)
    }
    composeRule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertIsDisplayed()
    composeRule.onNodeWithText(NO_PLAYLISTS_LABEL).assertDoesNotExist()

    showList = false
    composeRule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertIsDisplayed()
    composeRule.onNodeWithText(EMPTY_PLAYLIST_LABEL).assertDoesNotExist()
  }

  // ---- Wired to their view models ----------------------------------------------------------------

  /** The same control on the screen has to reach the same action in the view model. */
  @Test
  fun theListAsksItsViewModel() {
    val source = StoredPlaylistSource(playlist(0), songs = List(2, ::song))
    val viewModel = PlaylistsViewModel(source)
    composeRule.setContent {
      PlaylistsScreen(
        folder = "",
        onOpenFolder = { actions += "folder($it)" },
        onOpenPlaylist = { actions += "open($it)" },
        onNewPlaylist = { actions += "new" },
        viewModel = viewModel,
      )
    }

    composeRule.onNodeWithText(playlistName(0)).performClick()
    composeRule.onNodeWithText(RETRY_LABEL).performClick()
    composeRule.waitForIdle()

    assertThat(actions).containsExactly("open(p0)")
    // Once for the view model, once for the tap: the first showing is not a third.
    assertThat(source.calls).containsExactly("resume", "refresh", "refresh")
  }

  @Test
  fun aPlaylistAsksItsViewModel() {
    val source = StoredPlaylistSource(playlist(0), songs = List(3, ::song))
    val viewModel = PlaylistViewModel(source)
    val editor = PlaylistEditViewModel(NoPlaylistEdits)
    val playing = NowPlayingViewModel(MutableStateFlow(null))
    composeRule.setContent {
      PlaylistScreen(
        playlistId = "p0",
        onBack = { actions += "back" },
        onOpenPlayer = { actions += "player" },
        onAddToPlaylist = { songs -> actions += "toPlaylist(${songs.map { it.id }})" },
        editor = editor,
        viewModel = viewModel,
        playing = playing,
      )
    }
    composeRule.onNodeWithText("Song 1").assertIsDisplayed()

    composeRule.onNodeWithText("Song 1").performClick()
    assertThat(actions).containsExactly("player")
    composeRule.onAllNodesWithContentDescription(SONG_MENU_LABEL)[2].performClick()
    composeRule.onNodeWithText(PLAY_NEXT_LABEL).performClick()
    composeRule.onAllNodesWithContentDescription(SONG_MENU_LABEL)[0].performClick()
    composeRule.onNodeWithText(ADD_TO_QUEUE_LABEL).performClick()
    composeRule.onNodeWithContentDescription(ALL_SONGS_MENU_LABEL).performClick()
    composeRule.onNodeWithText(PLAY_ALL_NEXT_LABEL).performClick()
    composeRule.onNodeWithContentDescription(ALL_SONGS_MENU_LABEL).performClick()
    composeRule.onNodeWithText(ADD_ALL_TO_QUEUE_LABEL).performClick()
    composeRule.onNodeWithText(KEEP_OFFLINE_LABEL).performClick()
    composeRule.onNodeWithText(RETRY_LABEL).performClick()
    composeRule.waitForIdle()

    assertThat(source.calls).containsExactly(
      "refresh(p0)",
      "play([s0, s1, s2], 1)",
      "next([s2])",
      "enqueue([s0])",
      "next([s0, s1, s2])",
      "enqueue([s0, s1, s2])",
      "keep(p0, [s0, s1, s2])",
      "refresh(p0)",
    )
    // Queueing leaves the reader in the playlist they are adding from.
    assertThat(actions).containsExactly("player")
  }

  private fun topOf(text: String): Float =
    composeRule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top

  private fun showList(uiState: PlaylistsUiState) = composeRule.setContent { list(uiState) }

  private fun showPlaylist(uiState: PlaylistUiState) = composeRule.setContent { playlistScreen(uiState) }

  @Composable
  private fun list(uiState: PlaylistsUiState, folder: String = "") = PlaylistsScreen(
    uiState = uiState,
    folder = folder,
    onOpenFolder = { actions += "folder($it)" },
    onOpenPlaylist = { actions += "open($it)" },
    onNewPlaylist = { actions += "new" },
    onLibrarySelected = { actions += "library($it)" },
    onRetry = { actions += "retry" },
  )

  @Composable
  private fun playlistScreen(uiState: PlaylistUiState) = PlaylistScreen(
    uiState = uiState,
    playingSongId = playing,
    actions = PlaylistActions(
      onBack = { actions += "back" },
      onPlay = { actions += "playAll" },
      onShuffle = { actions += "shuffle" },
      onPlayAllNext = { actions += "playAllNext" },
      onAddAllToQueue = { actions += "addAllToQueue" },
      onAddAllToPlaylist = { songs -> actions += "toPlaylist(${songs.map { it.id }})" },
      onRename = { actions += "rename(${it.id})" },
      onDelete = { actions += "delete(${it.id})" },
      onRemoveSong = { playlist, position, song -> actions += "removeSong(${playlist.id}, $position, ${song.id})" },
      onKeepOffline = { actions += "keep" },
      onRemoveOffline = { actions += "remove" },
      onRetryDownloads = { actions += "retryDownloads" },
      onRetry = { actions += "retry" },
      songs = SongActions(
        onClick = { actions += "play($it)" },
        onPlayNext = { actions += "playNext($it)" },
        onAddToQueue = { actions += "addToQueue($it)" },
        onAddToPlaylist = { actions += "toPlaylist([${it.id}])" },
      ),
    ),
  )

  private fun content(count: Int) = PlaylistsUiState.Content(
    playlists = List(count, ::playlist),
    filter = LibraryFilterState.Unknown,
    emptyReason = null,
  )

  private fun playlist(index: Int) = Playlist(
    id = "p$index",
    name = playlistName(index),
    songCount = 2,
    durationSeconds = 120,
    owner = "admin",
    coverArtId = null,
  )

  /** One per letter, ascending: the only shape the rail draws over. */
  private fun playlistName(index: Int) = "${'A' + index} Playlist"

  private fun song(index: Int) = Song(
    id = "s$index",
    libraryId = 1,
    title = "Song $index",
    albumId = null,
    albumName = null,
    artistId = null,
    artistName = "Fixture Artist",
    trackNumber = null,
    discNumber = null,
    durationSeconds = 60,
    suffix = "mp3",
    coverArtId = null,
  )
}

/** One playlist that is on the phone, and a server that is not there. Writes down what it is asked. */
private class StoredPlaylistSource(private val playlist: Playlist, private val songs: List<Song>) :
  PlaylistSource {

  val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())

  override val libraries = MutableStateFlow(emptyList<MusicLibrary>())
  override val selectedLibraryId = MutableStateFlow<Int?>(1)
  override fun selectLibrary(id: Int) = Unit

  override fun stored() = flowOf(StoredPlaylists(listOf(playlist), emptyMap()))
  override fun stored(playlistId: String, fallbackLibraryId: Int) =
    flowOf(PlaylistWithSongs(playlist, songs).takeIf { playlistId == playlist.id })

  override suspend fun refresh(): Int {
    calls += "refresh"
    throw IOException("no route to host")
  }

  override suspend fun refresh(playlistId: String) {
    calls += "refresh($playlistId)"
    throw IOException("no route to host")
  }

  override suspend fun play(songs: List<Song>, startIndex: Int) {
    calls += "play(${songs.map { it.id }}, $startIndex)"
  }

  override suspend fun enqueue(songs: List<Song>) {
    calls += "enqueue(${songs.map { it.id }})"
  }

  override suspend fun playNext(songs: List<Song>) {
    calls += "next(${songs.map { it.id }})"
  }

  override fun kept() = flowOf(emptyList<OfflinePlaylist>())
  override val downloads = flowOf<DownloadActivity>(DownloadActivity.Idle)

  override suspend fun keep(playlist: Playlist, songs: List<Song>) {
    calls += "keep(${playlist.id}, ${songs.map { it.id }})"
  }

  override suspend fun forget(playlistId: String) {
    calls += "forget($playlistId)"
  }

  override suspend fun keptCopy(playlistId: String): PlaylistWithSongs? = null

  override fun resumeDownloads() {
    calls += "resume"
  }

  override suspend fun username(): String? = null
}

/** Changing playlists is `PlaylistEditDialogsTest`'s. */
private object NoPlaylistEdits : PlaylistEditSource {
  override fun stored() = flowOf(StoredPlaylists(emptyList(), emptyMap()))
  override suspend fun username(): String? = null
  override suspend fun refresh() = Unit
  override suspend fun create(name: String, songs: List<Song>) = error("not asked here")
  override suspend fun add(playlist: Playlist, songs: List<Song>): Int = error("not asked here")
  override suspend fun removeSong(playlist: Playlist, position: Int, song: Song) = error("not asked here")
  override suspend fun rename(playlist: Playlist, name: String) = error("not asked here")
  override suspend fun delete(playlist: Playlist) = error("not asked here")
}

/** Clear of `FAST_SCROLL_MIN_ITEMS`, and inside the letters `A`..`X`. */
private const val LIST_WITH_A_RAIL = 24

private const val SCROLL_TIMEOUT_MILLIS = 5_000L
