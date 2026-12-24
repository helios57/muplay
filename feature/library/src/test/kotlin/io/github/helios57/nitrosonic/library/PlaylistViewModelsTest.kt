package io.github.helios57.nitrosonic.library

import io.github.helios57.nitrosonic.database.OfflinePlaylist
import io.github.helios57.nitrosonic.database.StoredPlaylists
import io.github.helios57.nitrosonic.database.SyncFailure
import io.github.helios57.nitrosonic.media.DownloadActivity
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.MusicLibrary
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.PlaylistWithSongs
import io.github.helios57.nitrosonic.model.Song
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Both playlist view models, whose job is to show what is stored **at once**, to ask the server
 * behind it, and to **say so when that fails**.
 *
 * The folds are [playlistsContent]'s and [playlistContent]'s and tested there. What is held here is
 * when the server is asked, and what is on the screen while it has not answered. The defect to
 * guard is `LibraryViewModel.shuffle`'s old one, a `runCatching` whose `getOrElse` turns a failure
 * into a legitimate-looking empty success: server asleep, open Playlists, "no playlists", no
 * explanation anywhere.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistViewModelsTest {

  private fun song(id: String, libraryId: Int = 1) = Song(
    id = id,
    libraryId = libraryId,
    title = id,
    albumId = "al",
    albumName = "An Album",
    artistId = "ar",
    artistName = "A Band",
    trackNumber = 1,
    discNumber = 1,
    durationSeconds = 100,
    suffix = "mp3",
    coverArtId = null,
    path = null,
  )

  private val roadTrip = Playlist(
    id = "p1",
    name = "Road Trip",
    songCount = 2,
    durationSeconds = 400,
    owner = "admin",
    coverArtId = null,
  )

  private val bedtime = Playlist(
    id = "p2",
    name = "Bedtime",
    songCount = 3,
    durationSeconds = 900,
    owner = "admin",
    coverArtId = null,
  )

  private class FakePlaylistSource(libraries: List<MusicLibrary> = emptyList()) : PlaylistSource {
    override val libraries = MutableStateFlow(libraries)
    override val selectedLibraryId = MutableStateFlow<Int?>(7)

    override fun selectLibrary(id: Int) {
      selectedLibraryId.value = id
    }

    /** What is on the phone. A refresh writes here, as the repository's does. */
    val listing = MutableStateFlow(StoredPlaylists(emptyList(), emptyMap()))
    override fun stored(): Flow<StoredPlaylists> = listing

    val songsOf = MutableStateFlow<Map<String, PlaylistWithSongs>>(emptyMap())
    val storedCalls = mutableListOf<Pair<String, Int>>()
    override fun stored(playlistId: String, fallbackLibraryId: Int): Flow<PlaylistWithSongs?> {
      storedCalls += playlistId to fallbackLibraryId
      return songsOf.map { it[playlistId] }
    }

    var playlistsAnswer: suspend () -> List<Playlist> = { emptyList() }
    var playlistsCallCount = 0
    override suspend fun refresh(): Int {
      playlistsCallCount++
      val listed = playlistsAnswer()
      listing.update { it.copy(playlists = listed) }
      return listed.size
    }

    val playlistCalls = mutableListOf<String>()
    var playlistAnswer: suspend () -> PlaylistWithSongs = { error("not set") }
    override suspend fun refresh(playlistId: String) {
      playlistCalls += playlistId
      val answer = playlistAnswer()
      songsOf.update { it + (playlistId to answer) }
    }

    val playCalls = mutableListOf<Pair<List<String>, Int>>()
    override suspend fun play(songs: List<Song>, startIndex: Int) {
      playCalls += songs.map { it.id } to startIndex
    }

    /** The two queue edits, kept apart: appending and inserting are different promises. */
    val enqueueCalls = mutableListOf<List<String>>()
    override suspend fun enqueue(songs: List<Song>) {
      enqueueCalls += songs.map { it.id }
    }

    val playNextCalls = mutableListOf<List<String>>()
    override suspend fun playNext(songs: List<Song>) {
      playNextCalls += songs.map { it.id }
    }

    val keptFlow = MutableStateFlow<List<OfflinePlaylist>>(emptyList())
    override fun kept() = keptFlow

    override val downloads = MutableStateFlow<DownloadActivity>(DownloadActivity.Idle)

    val keepCalls = mutableListOf<Pair<String, List<String>>>()
    override suspend fun keep(playlist: Playlist, songs: List<Song>) {
      keepCalls += playlist.id to songs.map { it.id }
    }

    val forgetCalls = mutableListOf<String>()
    override suspend fun forget(playlistId: String) {
      forgetCalls += playlistId
    }

    var keptCopyAnswer: PlaylistWithSongs? = null
    override suspend fun keptCopy(playlistId: String) = keptCopyAnswer

    override suspend fun username(): String? = "admin"

    var resumeCalls = 0
    override fun resumeDownloads() {
      resumeCalls++
    }
  }

  private val music = MusicLibrary(1, "Music", LibraryRole.MUSIC)
  private val books = MusicLibrary(2, "Audiobooks", LibraryRole.AUDIOBOOKS)

  private val dispatcher = StandardTestDispatcher()

  @BeforeEach fun setUp() = Dispatchers.setMain(dispatcher)

  @AfterEach fun tearDown() = Dispatchers.resetMain()

  /**
   * `uiState` is `WhileSubscribed`, so it holds its initial `Loading` until somebody collects --
   * which is what the screen does and what a test that reads `.value` cold silently does not.
   */
  private fun TestScope.warm(source: FakePlaylistSource): PlaylistsViewModel {
    val vm = PlaylistsViewModel(source)
    backgroundScope.launch { vm.uiState.collect {} }
    return vm
  }

  /**
   * Every state [uiState] takes from here on. Collected eagerly: a collector that waits for its
   * turn is handed only the newest state, and misses exactly the short one a blink is.
   */
  private fun <T> TestScope.everythingShownBy(uiState: StateFlow<T>): List<T> {
    val shown = mutableListOf<T>()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { uiState.collect { shown += it } }
    return shown
  }

  /** A server that takes a moment to turn out to be away, as a real one does. */
  private suspend fun noAnswer(): Nothing {
    delay(ROUND_TRIP_MILLIS)
    throw IOException("no route to host")
  }

  @Test
  fun `the list is read once the screen exists`() = runTest {
    val source = FakePlaylistSource(listOf(music))
    source.playlistsAnswer = { listOf(roadTrip) }

    val vm = warm(source)
    advanceUntilIdle()

    val state = vm.uiState.value as PlaylistsUiState.Content
    assertThat(state.playlists).containsExactly(roadTrip)
    assertThat(state.emptyReason).isNull()
  }

  @Test
  fun `a failure to load the list is reported, not rendered as an empty library`() = runTest {
    // The defect named in this class's doc. `Failed` and `Content(emptyList())` are two different
    // things and only one of them is the user's fault to fix.
    val source = FakePlaylistSource(listOf(music))
    source.playlistsAnswer = { throw IOException("no route to host") }

    val vm = warm(source)
    advanceUntilIdle()

    assertThat(vm.uiState.value).isEqualTo(PlaylistsUiState.Failed(SyncFailure.Unreachable))
  }

  @Test
  fun `a server with no playlists is content, not a failure`() = runTest {
    val source = FakePlaylistSource(listOf(music))
    source.playlistsAnswer = { emptyList() }

    val vm = warm(source)
    advanceUntilIdle()

    val state = vm.uiState.value as PlaylistsUiState.Content
    assertThat(state.playlists).isEmpty()
    assertThat(state.emptyReason).isEqualTo(PlaylistsEmptyReason.NoneAtAll)
  }

  // ---- What is stored is what is shown -----------------------------------------------------------

  @Test
  fun `the stored playlists are on the screen while the server has not answered`() = runTest {
    val source = FakePlaylistSource(listOf(music))
    source.listing.value = StoredPlaylists(listOf(roadTrip), emptyMap())
    source.playlistsAnswer = { awaitCancellation() }

    val vm = warm(source)
    advanceUntilIdle()

    assertThat((vm.uiState.value as PlaylistsUiState.Content).playlists).containsExactly(roadTrip)
  }

  @Test
  fun `a refresh that finds nothing new does not touch the screen`() = runTest {
    // No blink and no lost scroll position, which is what any state in between would cost.
    val source = FakePlaylistSource(listOf(music))
    source.playlistsAnswer = { listOf(roadTrip) }
    val vm = PlaylistsViewModel(source)
    val shown = everythingShownBy(vm.uiState)
    advanceUntilIdle()
    val before = shown.toList()

    vm.refresh()
    advanceUntilIdle()

    assertThat(source.playlistsCallCount).isEqualTo(2)
    assertThat(before.last()).isInstanceOf(PlaylistsUiState.Content::class.java)
    assertThat(shown).isEqualTo(before)
  }

  @Test
  fun `the stored playlists stay when the server goes away, with the reason beside them`() = runTest {
    val source = FakePlaylistSource(listOf(music))
    source.playlistsAnswer = { listOf(roadTrip) }
    val vm = warm(source)
    advanceUntilIdle()

    source.playlistsAnswer = { throw IOException("no route to host") }
    vm.refresh()
    advanceUntilIdle()

    val state = vm.uiState.value as PlaylistsUiState.Content
    assertThat(state.playlists).containsExactly(roadTrip)
    assertThat(state.outOfDate).isEqualTo(SyncFailure.Unreachable)
  }

  @Test
  fun `a refresh that fails again leaves the list and its notice as they are`() = runTest {
    val source = FakePlaylistSource(listOf(music))
    source.playlistsAnswer = { listOf(roadTrip) }
    val vm = PlaylistsViewModel(source)
    val shown = everythingShownBy(vm.uiState)
    advanceUntilIdle()
    source.playlistsAnswer = { noAnswer() }
    vm.refresh()
    advanceUntilIdle()
    val before = shown.toList()

    vm.refresh()
    advanceUntilIdle()

    assertThat((before.last() as PlaylistsUiState.Content).outOfDate).isEqualTo(SyncFailure.Unreachable)
    assertThat(shown).isEqualTo(before)
  }

  @Test
  fun `trying again with nothing to show says that it is trying`() = runTest {
    // Otherwise the button does nothing for as long as the connection takes to time out.
    val source = FakePlaylistSource(listOf(music))
    source.playlistsAnswer = { noAnswer() }
    val vm = PlaylistsViewModel(source)
    val shown = everythingShownBy(vm.uiState)
    advanceUntilIdle()

    vm.refresh()
    advanceUntilIdle()

    val failed = PlaylistsUiState.Failed(SyncFailure.Unreachable)
    assertThat(shown).containsExactly(PlaylistsUiState.Loading, failed, PlaylistsUiState.Loading, failed)
  }

  @Test
  fun `asking again drops the request before it, which does not then count as failed`() = runTest {
    val source = FakePlaylistSource(listOf(music))
    source.playlistsAnswer = { awaitCancellation() }
    val vm = PlaylistsViewModel(source)
    val shown = everythingShownBy(vm.uiState)
    advanceUntilIdle()

    source.playlistsAnswer = { delay(ROUND_TRIP_MILLIS); listOf(roadTrip) }
    vm.refresh()
    advanceUntilIdle()

    assertThat(shown).hasSize(2)
    assertThat(shown.first()).isEqualTo(PlaylistsUiState.Loading)
    assertThat((shown.last() as PlaylistsUiState.Content).playlists).containsExactly(roadTrip)
  }

  // ---- the library filter --------------------------------------------------------------------
  //
  // Asked for as *"I want to be able to filter playlists and folders by library"*. The rule itself
  // is `playlistsContent`'s and is unit tested there; what this holds is the wiring -- that
  // switching library re-folds what is stored rather than re-reading the server.

  @Test
  fun `switching library shows that library's playlists without asking the server`() = runTest {
    // The defect this guards: a filter wired as a re-fetch, one request per tap on a chip.
    val source = FakePlaylistSource(listOf(music, books))
    source.selectedLibraryId.value = 1
    source.listing.value = StoredPlaylists(emptyList(), mapOf("p1" to setOf(1), "p2" to setOf(2)))
    source.playlistsAnswer = { listOf(roadTrip, bedtime) }
    val vm = warm(source)
    advanceUntilIdle()
    assertThat((vm.uiState.value as PlaylistsUiState.Content).playlists).containsExactly(roadTrip)

    vm.selectLibrary(2)
    advanceUntilIdle()

    assertThat((vm.uiState.value as PlaylistsUiState.Content).playlists).containsExactly(bedtime)
    assertThat(source.playlistsCallCount).isEqualTo(1)
  }

  @Test
  fun `opening a playlist reads it with the library the user is browsing as the stamp`() = runTest {
    val source = FakePlaylistSource()
    source.playlistAnswer = { PlaylistWithSongs(roadTrip, listOf(song("a"), song("b"))) }
    val vm = PlaylistViewModel(source)

    vm.open("p1")
    advanceUntilIdle()

    // 7 is the selected library, and it reaches the source as the fallback stamp -- the value
    // `PlaylistRepository` uses only for entries the mirror has never seen.
    assertThat(source.storedCalls).containsExactly("p1" to 7)
    assertThat(source.playlistCalls).containsExactly("p1")
    assertThat(vm.uiState.value)
      .isEqualTo(PlaylistUiState.Content(roadTrip, listOf(song("a"), song("b")), canEdit = true))
  }

  @Test
  fun `playing a playlist starts at the row that was tapped, in the playlist's own order`() =
    runTest {
      // Order is the whole point of a playlist: sorting it would silently discard the one piece of
      // information the user put into it.
      val source = FakePlaylistSource()
      val songs = listOf(song("c"), song("a"), song("b"))
      source.playlistAnswer = { PlaylistWithSongs(roadTrip, songs) }
      val vm = PlaylistViewModel(source)
      vm.open("p1")
      advanceUntilIdle()

      vm.play(1)
      advanceUntilIdle()

      assertThat(source.playCalls.single()).isEqualTo(listOf("c", "a", "b") to 1)
    }

  @Test
  fun `shuffling a playlist plays all of it in another order`() = runTest {
    val source = FakePlaylistSource()
    val songs = (1..40).map { song("s$it") }
    source.playlistAnswer = { PlaylistWithSongs(roadTrip, songs) }
    val vm = PlaylistViewModel(source)
    vm.open("p1")
    advanceUntilIdle()

    vm.shuffle()
    advanceUntilIdle()

    val (queue, startIndex) = source.playCalls.single()
    assertThat(startIndex).isZero
    assertThat(queue).containsExactlyInAnyOrderElementsOf(songs.map { it.id })
    assertThat(queue).isNotEqualTo(songs.map { it.id })
  }

  @Test
  fun `a playlist that cannot be read says so`() = runTest {
    val source = FakePlaylistSource()
    source.playlistAnswer = { throw IOException("gone") }
    val vm = PlaylistViewModel(source)

    vm.open("p1")
    advanceUntilIdle()

    assertThat(vm.uiState.value).isEqualTo(PlaylistUiState.Failed(SyncFailure.Unreachable))
  }

  @Test
  fun `a tap that names no row starts nothing`() = runTest {
    // `uiState` drops back to Loading five seconds after the screen goes away, so a stale tap can
    // genuinely arrive here with nothing loaded.
    val source = FakePlaylistSource()
    val vm = PlaylistViewModel(source)

    vm.play(0)
    advanceUntilIdle()

    assertThat(source.playCalls).isEmpty()
  }

  @Test
  fun `a row the playlist does not have starts nothing`() = runTest {
    val source = FakePlaylistSource()
    source.playlistAnswer = { PlaylistWithSongs(roadTrip, listOf(song("a"))) }
    val vm = PlaylistViewModel(source)
    vm.open("p1")
    advanceUntilIdle()

    vm.play(3)
    // Both ends, for the reason `FolderViewModelTest` gives at its own row-index test.
    vm.play(-1)
    advanceUntilIdle()

    assertThat(source.playCalls).isEmpty()
  }

  @Test
  fun `shuffling an empty playlist starts nothing`() = runTest {
    // A playlist someone emptied on the server is a Content state with no songs, so this is the
    // one empty case that reaches shuffle looking loaded. Starting it would put the player on
    // screen with nothing in it.
    val source = FakePlaylistSource()
    source.playlistAnswer = { PlaylistWithSongs(roadTrip, emptyList()) }
    val vm = PlaylistViewModel(source)
    vm.open("p1")
    advanceUntilIdle()

    vm.shuffle()
    advanceUntilIdle()

    assertThat(source.playCalls).isEmpty()
  }

  @Test
  fun `shuffling before the playlist has loaded starts nothing`() = runTest {
    val source = FakePlaylistSource()
    val vm = PlaylistViewModel(source)

    vm.shuffle()
    advanceUntilIdle()

    assertThat(source.playCalls).isEmpty()
  }

  @Test
  fun `a stored playlist opens at once and is brought up to date behind that`() = runTest {
    val source = FakePlaylistSource()
    source.songsOf.value = mapOf("p1" to PlaylistWithSongs(roadTrip, listOf(song("a"))))
    val answer = CompletableDeferred<PlaylistWithSongs>()
    source.playlistAnswer = { answer.await() }
    val vm = PlaylistViewModel(source)

    vm.open("p1")
    advanceUntilIdle()
    assertThat((vm.uiState.value as PlaylistUiState.Content).songs.map { it.id }).containsExactly("a")

    answer.complete(PlaylistWithSongs(roadTrip, listOf(song("a"), song("b"))))
    advanceUntilIdle()
    assertThat((vm.uiState.value as PlaylistUiState.Content).songs.map { it.id }).containsExactly("a", "b")
  }

  @Test
  fun `reopening the playlist on screen asks again without taking it away`() = runTest {
    // `open` runs from a `LaunchedEffect(playlistId)`, which re-runs on configuration change and
    // on every return to this screen. Dropping back to Loading there makes the list blink away
    // and forget how far it was scrolled.
    val source = FakePlaylistSource()
    source.playlistAnswer = { PlaylistWithSongs(roadTrip, listOf(song("a"))) }
    val vm = PlaylistViewModel(source)
    vm.open("p1")
    advanceUntilIdle()
    val shown = everythingShownBy(vm.uiState)

    vm.open("p1")
    advanceUntilIdle()

    assertThat(source.playlistCalls).containsExactly("p1", "p1")
    assertThat(shown).containsExactly(PlaylistUiState.Content(roadTrip, listOf(song("a")), canEdit = true))
  }

  @Test
  fun `a late answer about the playlist opened before says nothing about this one`() = runTest {
    val source = FakePlaylistSource()
    source.songsOf.value = mapOf(
      "p1" to PlaylistWithSongs(roadTrip, listOf(song("a"))),
      "p2" to PlaylistWithSongs(bedtime, listOf(song("b"))),
    )
    val late = CompletableDeferred<PlaylistWithSongs>()
    source.playlistAnswer = { late.await() }
    val vm = PlaylistViewModel(source)
    vm.open("p1")
    advanceUntilIdle()
    source.playlistAnswer = { PlaylistWithSongs(bedtime, listOf(song("b"))) }
    vm.open("p2")
    advanceUntilIdle()

    late.completeExceptionally(IOException("timed out at last"))
    advanceUntilIdle()

    assertThat(vm.uiState.value).isEqualTo(PlaylistUiState.Content(bedtime, listOf(song("b")), canEdit = true))
  }

  @Test
  fun `opening a different playlist does read it`() = runTest {
    // The other half of the guard above, and the one that makes it a guard rather than a lock:
    // navigating from one playlist to another reuses this view model in the same back stack entry
    // only if the screens are the same route, but the id it is asked for really has changed.
    val source = FakePlaylistSource()
    source.playlistAnswer = { PlaylistWithSongs(roadTrip, listOf(song("a"))) }
    val vm = PlaylistViewModel(source)
    vm.open("p1")
    advanceUntilIdle()

    vm.open("p2")
    advanceUntilIdle()

    assertThat(source.playlistCalls).containsExactly("p1", "p2")
  }

  /**
   * **One song, and nothing started.** A playlist is the list most likely to be queued a track at a
   * time rather than played whole, and the control that does it must leave the current track alone.
   */
  @Test
  fun `adding a track to the queue queues that one track and starts nothing`() = runTest {
    val source = FakePlaylistSource()
    source.playlistAnswer = { PlaylistWithSongs(roadTrip, listOf(song("a"), song("b"), song("c"))) }
    val vm = PlaylistViewModel(source)
    vm.open("p1")
    advanceUntilIdle()

    vm.enqueue(2)
    advanceUntilIdle()

    assertThat(source.enqueueCalls).containsExactly(listOf("c"))
    assertThat(source.playNextCalls).isEmpty()
    assertThat(source.playCalls).isEmpty()
  }

  @Test
  fun `playing a track next inserts that one track and starts nothing`() = runTest {
    val source = FakePlaylistSource()
    source.playlistAnswer = { PlaylistWithSongs(roadTrip, listOf(song("a"), song("b"))) }
    val vm = PlaylistViewModel(source)
    vm.open("p1")
    advanceUntilIdle()

    vm.playNext(1)
    advanceUntilIdle()

    assertThat(source.playNextCalls).containsExactly(listOf("b"))
    assertThat(source.enqueueCalls).isEmpty()
    assertThat(source.playCalls).isEmpty()
  }

  /**
   * The other guard on the queue path: a tap before `open` has answered reads a state that is not
   * `Content`, which is a different branch from an out-of-range index. `:feature:library`'s 1.00
   * BRANCH floor over this class is what found it missing.
   */
  @Test
  fun `queueing a row before the playlist has loaded touches nothing`() = runTest {
    val source = FakePlaylistSource()
    val vm = PlaylistViewModel(source)

    vm.enqueue(0)
    vm.playNext(0)
    advanceUntilIdle()

    assertThat(source.enqueueCalls).isEmpty()
    assertThat(source.playNextCalls).isEmpty()
  }

  // ---- the whole playlist at once ---------------------------------------------------------------

  @Test
  fun `adding the whole playlist to the queue queues every track in order and starts nothing`() =
    runTest {
      val source = FakePlaylistSource()
      source.playlistAnswer = { PlaylistWithSongs(roadTrip, listOf(song("a"), song("b"), song("c"))) }
      val vm = PlaylistViewModel(source)
      vm.open("p1")
      advanceUntilIdle()

      vm.enqueueAll()
      advanceUntilIdle()

      assertThat(source.enqueueCalls).containsExactly(listOf("a", "b", "c"))
      assertThat(source.playNextCalls).isEmpty()
      assertThat(source.playCalls).isEmpty()
    }

  @Test
  fun `playing the whole playlist next inserts every track in order and starts nothing`() =
    runTest {
      val source = FakePlaylistSource()
      source.playlistAnswer = { PlaylistWithSongs(roadTrip, listOf(song("a"), song("b"))) }
      val vm = PlaylistViewModel(source)
      vm.open("p1")
      advanceUntilIdle()

      vm.playAllNext()
      advanceUntilIdle()

      assertThat(source.playNextCalls).containsExactly(listOf("a", "b"))
      assertThat(source.enqueueCalls).isEmpty()
      assertThat(source.playCalls).isEmpty()
    }

  @Test
  fun `queueing the whole playlist before it has loaded touches nothing`() = runTest {
    val source = FakePlaylistSource()
    val vm = PlaylistViewModel(source)

    vm.enqueueAll()
    vm.playAllNext()
    advanceUntilIdle()

    assertThat(source.enqueueCalls).isEmpty()
    assertThat(source.playNextCalls).isEmpty()
  }

  /** `play`'s range guard, on the queue path, which is a different one. */
  @Test
  fun `queueing a row the playlist does not have touches nothing`() = runTest {
    val source = FakePlaylistSource()
    source.playlistAnswer = { PlaylistWithSongs(roadTrip, listOf(song("a"))) }
    val vm = PlaylistViewModel(source)
    vm.open("p1")
    advanceUntilIdle()

    vm.enqueue(3)
    vm.playNext(-1)
    advanceUntilIdle()

    assertThat(source.enqueueCalls).isEmpty()
    assertThat(source.playNextCalls).isEmpty()
  }

  @Test
  fun `keeping a playlist downloads the songs on screen, in their order`() = runTest {
    val source = FakePlaylistSource()
    source.playlistAnswer = { PlaylistWithSongs(roadTrip, listOf(song("b"), song("a"))) }
    val vm = PlaylistViewModel(source)
    vm.open("p1")
    advanceUntilIdle()

    vm.keepOffline()
    advanceUntilIdle()

    assertThat(source.keepCalls).containsExactly("p1" to listOf("b", "a"))
  }

  @Test
  fun `the playlist screen follows the download as it arrives`() = runTest {
    val source = FakePlaylistSource()
    source.playlistAnswer = { PlaylistWithSongs(roadTrip, listOf(song("a"), song("b"))) }
    val vm = PlaylistViewModel(source)
    vm.open("p1")
    advanceUntilIdle()
    assertThat((vm.uiState.value as PlaylistUiState.Content).offline).isEqualTo(OfflineStatus.NotKept)

    source.keptFlow.value = listOf(OfflinePlaylist(roadTrip, total = 2, downloaded = 1))
    advanceUntilIdle()
    assertThat((vm.uiState.value as PlaylistUiState.Content).offline).isEqualTo(OfflineStatus.Downloading(1, 2))

    source.keptFlow.value = listOf(OfflinePlaylist(roadTrip, total = 2, downloaded = 2))
    advanceUntilIdle()
    assertThat((vm.uiState.value as PlaylistUiState.Content).offline).isEqualTo(OfflineStatus.Kept)

    vm.removeOffline()
    advanceUntilIdle()
    assertThat(source.forgetCalls).containsExactly("p1")
  }

  @Test
  fun `an unreachable server opens the kept copy instead of an error`() = runTest {
    val source = FakePlaylistSource()
    source.playlistAnswer = { throw IOException("no route to host") }
    source.keptCopyAnswer = PlaylistWithSongs(roadTrip, listOf(song("a")))
    val vm = PlaylistViewModel(source)

    vm.open("p1")
    advanceUntilIdle()

    val state = vm.uiState.value as PlaylistUiState.Content
    assertThat(state.fromKept).isTrue
    assertThat(state.songs.map { it.id }).containsExactly("a")
    // Re-keeping the kept copy would overwrite the full playlist with its downloaded part.
    vm.keepOffline()
    advanceUntilIdle()
    assertThat(source.keepCalls).isEmpty()
  }

  @Test
  fun `a playlist that is not kept still reports the failure`() = runTest {
    val source = FakePlaylistSource()
    source.playlistAnswer = { throw IOException("no route to host") }
    val vm = PlaylistViewModel(source)

    vm.open("p1")
    advanceUntilIdle()

    assertThat(vm.uiState.value).isInstanceOf(PlaylistUiState.Failed::class.java)
  }

  @Test
  fun `opening the list resumes downloads a lost connection stopped`() = runTest {
    val source = FakePlaylistSource()

    warm(source)
    advanceUntilIdle()

    assertThat(source.resumeCalls).isEqualTo(1)
  }

  @Test
  fun `coming back to the list asks the server again, the first showing does not ask twice`() = runTest {
    val source = FakePlaylistSource()
    source.playlistsAnswer = { listOf(roadTrip) }
    val vm = warm(source)
    advanceUntilIdle()

    vm.onShown()
    advanceUntilIdle()
    assertThat(source.playlistsCallCount).isEqualTo(1)

    // Signed in somewhere else meanwhile: the list must be that server's, not the last one's.
    source.playlistsAnswer = { listOf(bedtime) }
    vm.onShown()
    advanceUntilIdle()

    assertThat(source.playlistsCallCount).isEqualTo(2)
    assertThat((vm.uiState.value as PlaylistsUiState.Content).playlists).containsExactly(bedtime)
  }

  @Test
  fun `reopening a kept copy asks the server again once it is back`() = runTest {
    val source = FakePlaylistSource()
    source.playlistAnswer = { throw IOException("no route to host") }
    source.keptCopyAnswer = PlaylistWithSongs(roadTrip, listOf(song("a")))
    val vm = PlaylistViewModel(source)
    vm.open("p1")
    advanceUntilIdle()

    source.playlistAnswer = { PlaylistWithSongs(roadTrip, listOf(song("a"), song("b"))) }
    vm.open("p1")
    advanceUntilIdle()

    val state = vm.uiState.value as PlaylistUiState.Content
    assertThat(state.fromKept).isFalse
    assertThat(state.songs).hasSize(2)
  }

  @Test
  fun `trying again keeps the kept copy on screen while the server stays away`() = runTest {
    val source = FakePlaylistSource()
    source.playlistAnswer = { throw IOException("no route to host") }
    source.keptCopyAnswer = PlaylistWithSongs(roadTrip, listOf(song("a")))
    val vm = PlaylistViewModel(source)
    vm.open("p1")
    advanceUntilIdle()

    vm.retry()
    advanceUntilIdle()

    assertThat(source.playlistCalls).hasSize(2)
    assertThat((vm.uiState.value as PlaylistUiState.Content).fromKept).isTrue
  }

  @Test
  fun `reopening a playlist that failed asks the server again`() = runTest {
    // Only a live answer is kept across a reopen; an error is what the server could not give last
    // time, and showing it again without asking would leave the screen stuck on it.
    val source = FakePlaylistSource()
    source.playlistAnswer = { throw IOException("no route to host") }
    val vm = PlaylistViewModel(source)
    vm.open("p1")
    advanceUntilIdle()
    assertThat(vm.uiState.value).isInstanceOf(PlaylistUiState.Failed::class.java)

    source.playlistAnswer = { PlaylistWithSongs(roadTrip, listOf(song("a"))) }
    vm.open("p1")
    advanceUntilIdle()

    assertThat(source.playlistCalls).hasSize(2)
    assertThat(vm.uiState.value).isInstanceOf(PlaylistUiState.Content::class.java)
  }

  @Test
  fun `trying again on a playlist that failed says that it is trying`() = runTest {
    val source = FakePlaylistSource()
    source.playlistAnswer = { noAnswer() }
    val vm = PlaylistViewModel(source)
    vm.open("p1")
    val shown = everythingShownBy(vm.uiState)
    advanceUntilIdle()

    vm.retry()
    advanceUntilIdle()

    val failed = PlaylistUiState.Failed(SyncFailure.Unreachable)
    assertThat(shown).containsExactly(PlaylistUiState.Loading, failed, PlaylistUiState.Loading, failed)
  }

  @Test
  fun `trying again with no playlist open reads nothing`() = runTest {
    val source = FakePlaylistSource()
    val vm = PlaylistViewModel(source)

    vm.retry()
    advanceUntilIdle()

    assertThat(source.playlistCalls).isEmpty()
  }

  @Test
  fun `keeping or removing before the playlist has loaded touches nothing`() = runTest {
    val source = FakePlaylistSource()
    val vm = PlaylistViewModel(source)

    vm.keepOffline()
    vm.removeOffline()
    advanceUntilIdle()

    assertThat(source.keepCalls).isEmpty()
    assertThat(source.forgetCalls).isEmpty()
  }

  private companion object {
    const val ROUND_TRIP_MILLIS = 100L
  }
}
