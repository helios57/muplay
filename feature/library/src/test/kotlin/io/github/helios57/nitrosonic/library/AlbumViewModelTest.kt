package io.github.helios57.nitrosonic.library

import io.github.helios57.nitrosonic.model.Album
import io.github.helios57.nitrosonic.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Proves [AlbumViewModel] shows the *right* album, not just *an* album: every fake below knows
 * about two disjoint albums so a swapped id -- reading one value but passing a different one to
 * [AlbumSource.album]/[AlbumSource.songs], or vice versa -- has something to be caught against. A
 * single-album fixture could not tell "forwarded correctly" from "forwarded some constant that
 * happens to match this test's one value".
 *
 * [AlbumViewModel.load] takes the id as a plain argument rather than this class reading a
 * `SavedStateHandle` at construction -- see [AlbumViewModel]'s own doc for why: verified on a
 * real device that Navigation 3 leaves `savedStateHandle["albumId"]` null.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AlbumViewModelTest {

  private fun album(id: String, name: String, libraryId: Int) =
    Album(id, libraryId, name, "artist-1", "Test Artist", "al-$id", 3, 15)

  private fun song(id: String, title: String, albumId: String, libraryId: Int) =
    Song(id, libraryId, title, albumId, "Test Album", "artist-1", "Test Artist", 1, null, 5, "mp3", null)

  private class FakeAlbumSource : AlbumSource {
    val albumCalls = mutableListOf<String>()
    val songsCalls = mutableListOf<String>()
    val albumsById = mutableMapOf<String, Album?>()
    private val songsByAlbum = mutableMapOf<String, MutableStateFlow<List<Song>>>()

    fun setSongs(albumId: String, songs: List<Song>) {
      songsByAlbum.getOrPut(albumId) { MutableStateFlow(emptyList()) }.value = songs
    }

    override fun songs(albumId: String): Flow<List<Song>> {
      songsCalls += albumId
      return songsByAlbum.getOrPut(albumId) { MutableStateFlow(emptyList()) }
    }

    /** When set, [album] parks on it -- lets a test observe the state *while* a lookup is in
     *  flight, which is where N-3(b)'s false "no longer in your library" lived. */
    var albumGate: CompletableDeferred<Unit>? = null

    override suspend fun album(albumId: String): Album? {
      albumCalls += albumId
      albumGate?.await()
      return albumsById[albumId]
    }

    val coverArtCalls = mutableListOf<Pair<String, Int>>()
    override suspend fun coverArtUrl(coverArtId: String, sizePx: Int): String {
      coverArtCalls += coverArtId to sizePx
      return "cover:$coverArtId:$sizePx"
    }

    /** Song **ids** and the start index, so a test can assert which album was launched and from
     *  which track -- not merely that something was played. */
    val playCalls = mutableListOf<Pair<List<String>, Int>>()
    override suspend fun play(songs: List<Song>, startIndex: Int) {
      playCalls += songs.map { it.id } to startIndex
    }

    /** The two queue edits, kept apart: "append" and "insert after this one" are different
     *  promises, and one lambda handed to the wrong control is the defect this catches. */
    val enqueueCalls = mutableListOf<List<String>>()
    override suspend fun enqueue(songs: List<Song>) {
      enqueueCalls += songs.map { it.id }
    }

    val playNextCalls = mutableListOf<List<String>>()
    override suspend fun playNext(songs: List<Song>) {
      playNextCalls += songs.map { it.id }
    }
  }

  private val dispatcher = StandardTestDispatcher()

  @BeforeEach
  fun setUp() = Dispatchers.setMain(dispatcher)

  @AfterEach
  fun tearDown() = Dispatchers.resetMain()

  /** Same reasoning as `LibraryViewModelTest.warm`: [AlbumViewModel.uiState] is a
   * `combine(...).stateIn(WhileSubscribed(...))`, so it needs an active collector to run at all. */
  private fun TestScope.warm(source: FakeAlbumSource): AlbumViewModel {
    val vm = AlbumViewModel(source)
    backgroundScope.launch { vm.uiState.collect {} }
    return vm
  }

  @Test
  fun `before load is called the screen is Loading, not a crash or an empty album`() = runTest(dispatcher) {
    val vm = warm(FakeAlbumSource())
    dispatcher.scheduler.advanceUntilIdle()

    assertThat(vm.uiState.value).isEqualTo(AlbumUiState.Loading)
  }

  @Test
  fun `the album shown is the one load was called with, not a different one the source also knows`() =
    runTest(dispatcher) {
      val fake = FakeAlbumSource()
      fake.albumsById["a1"] = album("a1", "Correct Album", 1)
      fake.albumsById["a2"] = album("a2", "Wrong Album", 1)
      fake.setSongs("a1", listOf(song("s1", "Correct Track", "a1", 1)))
      fake.setSongs("a2", listOf(song("s2", "Wrong Track", "a2", 1)))

      val vm = warm(fake)
      vm.load("a1")
      dispatcher.scheduler.advanceUntilIdle()

      val content = vm.uiState.value as AlbumUiState.Content
      assertThat(content.album.id).isEqualTo("a1")
      assertThat(content.album.name).isEqualTo("Correct Album")
      assertThat(content.songs.map { it.title }).containsExactly("Correct Track")
      // Both calls carry the same id load() was given, not "a2" or any other value the fake also
      // knows an answer for.
      assertThat(fake.albumCalls).containsExactly("a1")
      assertThat(fake.songsCalls).containsExactly("a1")
    }

  @Test
  fun `a different load call shows the other album, proving the id is forwarded, not hardcoded`() =
    runTest(dispatcher) {
      val fake = FakeAlbumSource()
      fake.albumsById["a1"] = album("a1", "Correct Album", 1)
      fake.albumsById["a2"] = album("a2", "Wrong Album", 1)
      fake.setSongs("a2", listOf(song("s2", "Second Album Track", "a2", 1)))

      val vm = warm(fake)
      vm.load("a2")
      dispatcher.scheduler.advanceUntilIdle()

      val content = vm.uiState.value as AlbumUiState.Content
      assertThat(content.album.id).isEqualTo("a2")
      assertThat(content.songs.map { it.title }).containsExactly("Second Album Track")
    }

  @Test
  fun `loading a second, different album switches cleanly to it`() = runTest(dispatcher) {
    // flatMapLatest's own job: without it, the new album could combine with the previous id's
    // still-collecting songs flow instead of switching to the new one's.
    val fake = FakeAlbumSource()
    fake.albumsById["a1"] = album("a1", "First Album", 1)
    fake.albumsById["a2"] = album("a2", "Second Album", 1)
    fake.setSongs("a1", listOf(song("s1", "First Track", "a1", 1)))
    fake.setSongs("a2", listOf(song("s2", "Second Track", "a2", 1)))

    val vm = warm(fake)
    vm.load("a1")
    dispatcher.scheduler.advanceUntilIdle()
    assertThat((vm.uiState.value as AlbumUiState.Content).album.id).isEqualTo("a1")

    vm.load("a2")
    dispatcher.scheduler.advanceUntilIdle()

    val content = vm.uiState.value as AlbumUiState.Content
    assertThat(content.album.id).isEqualTo("a2")
    assertThat(content.songs.map { it.title }).containsExactly("Second Track")
  }

  @Test
  fun `song order from the mirror is preserved, not resorted`() = runTest(dispatcher) {
    val fake = FakeAlbumSource()
    fake.albumsById["a1"] = album("a1", "Album", 1)
    fake.setSongs(
      "a1",
      listOf(song("s3", "Third", "a1", 1), song("s1", "First", "a1", 1), song("s2", "Second", "a1", 1)),
    )

    val vm = warm(fake)
    vm.load("a1")
    dispatcher.scheduler.advanceUntilIdle()

    val content = vm.uiState.value as AlbumUiState.Content
    assertThat(content.songs.map { it.title }).containsExactly("Third", "First", "Second")
  }

  @Test
  fun `an album missing from the mirror is NotFound, not a crash or an empty Content`() = runTest(dispatcher) {
    // fake.albumsById has no entry for "gone" -- album() returns null, same as a real deleted
    // album a reconcile has already removed from the mirror.
    val fake = FakeAlbumSource()
    val vm = warm(fake)
    vm.load("gone")
    dispatcher.scheduler.advanceUntilIdle()

    assertThat(vm.uiState.value).isEqualTo(AlbumUiState.NotFound)
  }

  @Test
  fun `an album still being fetched is Loading, not the deleted-album message`() = runTest(dispatcher) {
    // N-3(b), task-9-review.md. `load()` clears the album row before the lookup returns, and this
    // view model used to read that cleared value as NotFound -- so between the songs flow's first
    // emission and the album arriving, a perfectly healthy album rendered "That album is no longer
    // in your library." The songs are already there below (setSongs before load), which is exactly
    // the shape a re-navigation produces on a device: this view model is Activity-scoped, so
    // album A -> back -> album B calls load("B") on an instance that already holds songs.
    val fake = FakeAlbumSource()
    fake.albumsById["a1"] = album("a1", "Still Loading", 1)
    fake.setSongs("a1", listOf(song("s1", "Track", "a1", 1)))
    val gate = CompletableDeferred<Unit>()
    fake.albumGate = gate

    val vm = warm(fake)
    vm.load("a1")
    dispatcher.scheduler.advanceUntilIdle()

    // Parked inside album(): the lookup has been issued and has not answered.
    assertThat(fake.albumCalls).containsExactly("a1")
    assertThat(vm.uiState.value).isEqualTo(AlbumUiState.Loading)

    gate.complete(Unit)
    dispatcher.scheduler.advanceUntilIdle()

    // ...and the same fetch, once it answers, is Content -- so this is a two-value observation of
    // the same field, not just "it was not NotFound once".
    val content = vm.uiState.value as AlbumUiState.Content
    assertThat(content.album.name).isEqualTo("Still Loading")
  }

  @Test
  fun `switching to another album shows Loading, never the previous album under the new id`() =
    runTest(dispatcher) {
      // The other half of N-3(b): `load()` resets the album row to Pending *before* it changes the
      // id, so `flatMapLatest`'s new inner flow cannot combine the new album's songs with the
      // previous album's still-Done row. Deleting that one line leaves the end state correct and
      // every other test in this class green -- it is only visible here, in the frame between the
      // switch and the answer, which on a device is the frame the user actually sees.
      val fake = FakeAlbumSource()
      fake.albumsById["a1"] = album("a1", "First Album", 1)
      fake.albumsById["a2"] = album("a2", "Second Album", 1)
      fake.setSongs("a1", listOf(song("s1", "First Track", "a1", 1)))
      fake.setSongs("a2", listOf(song("s2", "Second Track", "a2", 1)))

      val vm = warm(fake)
      vm.load("a1")
      dispatcher.scheduler.advanceUntilIdle()
      assertThat((vm.uiState.value as AlbumUiState.Content).album.name).isEqualTo("First Album")

      val gate = CompletableDeferred<Unit>()
      fake.albumGate = gate
      vm.load("a2")
      dispatcher.scheduler.advanceUntilIdle()

      // Not Content("First Album", Second Track) -- the previous album's row wearing the new
      // album's tracks is the exact frame this line exists to forbid.
      assertThat(vm.uiState.value).isEqualTo(AlbumUiState.Loading)

      gate.complete(Unit)
      dispatcher.scheduler.advanceUntilIdle()

      val content = vm.uiState.value as AlbumUiState.Content
      assertThat(content.album.name).isEqualTo("Second Album")
      assertThat(content.songs.map { it.title }).containsExactly("Second Track")
    }

  @Test
  fun `loading the same album twice never fetches it a second time, and keeps what is on screen`() =
    runTest(dispatcher) {
      // The early return in load(). Untested until review round 1 (N-3a): the class measured 1/2
      // BRANCH and deleting the guard outright left all 34 tests in this module green. Both halves
      // matter -- the call count proves the guard returns, and the state proves it returns
      // *before* the album row is cleared, i.e. that a redundant call cannot flash Loading over an
      // album the user is already reading.
      val fake = FakeAlbumSource()
      fake.albumsById["a1"] = album("a1", "Only Album", 1)
      fake.setSongs("a1", listOf(song("s1", "Only Track", "a1", 1)))

      val vm = warm(fake)
      vm.load("a1")
      dispatcher.scheduler.advanceUntilIdle()
      assertThat(fake.albumCalls).containsExactly("a1")

      vm.load("a1")
      dispatcher.scheduler.advanceUntilIdle()

      assertThat(fake.albumCalls).containsExactly("a1")
      val content = vm.uiState.value as AlbumUiState.Content
      assertThat(content.album.name).isEqualTo("Only Album")
      assertThat(content.songs.map { it.title }).containsExactly("Only Track")
    }

  @Test
  fun `coverArtUrl forwards the exact art id and size it is given, not a swapped or hardcoded pair`() =
    runTest(dispatcher) {
      val fake = FakeAlbumSource()
      fake.albumsById["a1"] = album("a1", "Album", 1)
      val vm = warm(fake)
      vm.load("a1")
      dispatcher.scheduler.advanceUntilIdle()

      val first = vm.coverArtUrl("al-abc", 64)
      val second = vm.coverArtUrl("al-xyz", 512)

      assertThat(fake.coverArtCalls).containsExactly("al-abc" to 64, "al-xyz" to 512)
      assertThat(first).isEqualTo("cover:al-abc:64")
      assertThat(second).isEqualTo("cover:al-xyz:512")
    }

  /**
   * This album's songs, from the row that was tapped, in the order the screen is showing them.
   *
   * Two disjoint observations of the index for the reason this project keeps rediscovering: a
   * `startIndex` hardcoded to 0 makes every track on an album screen play track 1, and one
   * observation cannot see it. The fixture's two albums have disjoint song ids, so a launcher fed
   * the *other* album's songs fails here as well.
   */
  @Test
  fun `playing a track launches this album's songs from that track`() = runTest(dispatcher) {
    val source = FakeAlbumSource()
    source.albumsById["a"] = album("a", "First", 1)
    source.setSongs("a", listOf(song("s1", "One", "a", 1), song("s2", "Two", "a", 1), song("s3", "Three", "a", 1)))
    val vm = warm(source)
    vm.load("a")
    advanceUntilIdle()

    vm.play(0)
    advanceUntilIdle()
    assertThat(source.playCalls).containsExactly(listOf("s1", "s2", "s3") to 0)

    vm.play(2)
    advanceUntilIdle()
    assertThat(source.playCalls)
      .containsExactly(listOf("s1", "s2", "s3") to 0, listOf("s1", "s2", "s3") to 2)
  }

  /**
   * The album that is on screen, not the one that was on screen before. The Activity-scoped view
   * model store this app installs means one instance really does serve album A then album B (see
   * [AlbumViewModel]'s own doc), so "plays the previous album's queue" is a reachable bug rather
   * than a hypothetical one.
   */
  @Test
  fun `playing a track after switching albums launches the album now on screen`() =
    runTest(dispatcher) {
      val source = FakeAlbumSource()
      source.albumsById["a"] = album("a", "First", 1)
      source.albumsById["b"] = album("b", "Second", 2)
      source.setSongs("a", listOf(song("s1", "One", "a", 1)))
      source.setSongs("b", listOf(song("t1", "Alpha", "b", 2), song("t2", "Beta", "b", 2)))
      val vm = warm(source)
      vm.load("a")
      advanceUntilIdle()
      vm.load("b")
      advanceUntilIdle()

      vm.play(1)
      advanceUntilIdle()

      assertThat(source.playCalls).containsExactly(listOf("t1", "t2") to 1)
    }

  /** A tap arriving before the album has loaded -- or after `stateIn(WhileSubscribed)` has dropped
   *  back to `Loading` -- must do nothing rather than launch an empty queue. */
  @Test
  fun `playing a track before the album has loaded touches nothing`() = runTest(dispatcher) {
    val source = FakeAlbumSource()
    val vm = warm(source)
    advanceUntilIdle()

    vm.play(0)
    advanceUntilIdle()

    assertThat(source.playCalls).isEmpty()
  }

  /**
   * **One song, and nothing played.** The whole point of the control the user asked for is that it
   * does not take over what is currently playing -- so the assertion that `play` was never called
   * is the load-bearing half, and an implementation that enqueued the album from the tapped index
   * (the shape `play` right beside it has) satisfies everything else.
   */
  @Test
  fun `adding a track to the queue queues that one track and starts nothing`() = runTest(dispatcher) {
    val source = loadedAlbum()
    val vm = warm(source)
    vm.load("a")
    advanceUntilIdle()

    vm.enqueue(1)
    advanceUntilIdle()

    assertThat(source.enqueueCalls).containsExactly(listOf("s2"))
    assertThat(source.playNextCalls).isEmpty()
    assertThat(source.playCalls).isEmpty()
  }

  @Test
  fun `playing a track next inserts that one track and starts nothing`() = runTest(dispatcher) {
    val source = loadedAlbum()
    val vm = warm(source)
    vm.load("a")
    advanceUntilIdle()

    vm.playNext(2)
    advanceUntilIdle()

    assertThat(source.playNextCalls).containsExactly(listOf("s3"))
    assertThat(source.enqueueCalls).isEmpty()
    assertThat(source.playCalls).isEmpty()
  }

  /**
   * The **other** guard on the queue path, and the reason `songAt` is written with `orEmpty`: a tap
   * that arrives before the album has loaded reads a `uiState` that is not `Content` at all, which
   * is a different branch from an index the loaded album does not have. Without this test that
   * branch is never taken and `:feature:library`'s 1.00 BRANCH floor over this class goes red --
   * which is how it was found, rather than by reading.
   */
  @Test
  fun `queueing a track before the album has loaded touches nothing`() = runTest(dispatcher) {
    val source = loadedAlbum()
    val vm = warm(source)
    advanceUntilIdle()

    vm.enqueue(0)
    vm.playNext(0)
    advanceUntilIdle()

    assertThat(source.enqueueCalls).isEmpty()
    assertThat(source.playNextCalls).isEmpty()
    assertThat(source.playCalls).isEmpty()
  }

  /** Same guard as `play`'s, and it needs its own test: a queue edit is a different code path. */
  @Test
  fun `queueing a row the album does not have touches nothing`() = runTest(dispatcher) {
    val source = loadedAlbum()
    val vm = warm(source)
    vm.load("a")
    advanceUntilIdle()

    vm.enqueue(9)
    vm.playNext(-1)
    advanceUntilIdle()

    assertThat(source.enqueueCalls).isEmpty()
    assertThat(source.playNextCalls).isEmpty()
  }

  // ---- the whole album at once -----------------------------------------------------------------
  //
  // The per-row control queues one song; these queue the record. Both assert on the **order** and
  // on `playCalls` being empty, because the failure worth catching is an implementation that
  // reached for `play` -- which is the method sitting right beside it that takes the same list.

  @Test
  fun `adding the whole album to the queue queues every track in order and starts nothing`() =
    runTest(dispatcher) {
      val source = loadedAlbum()
      val vm = warm(source)
      vm.load("a")
      advanceUntilIdle()

      vm.enqueueAll()
      advanceUntilIdle()

      assertThat(source.enqueueCalls).containsExactly(listOf("s1", "s2", "s3"))
      assertThat(source.playNextCalls).isEmpty()
      assertThat(source.playCalls).isEmpty()
    }

  @Test
  fun `playing the whole album next inserts every track in order and starts nothing`() =
    runTest(dispatcher) {
      val source = loadedAlbum()
      val vm = warm(source)
      vm.load("a")
      advanceUntilIdle()

      vm.playAllNext()
      advanceUntilIdle()

      assertThat(source.playNextCalls).containsExactly(listOf("s1", "s2", "s3"))
      assertThat(source.enqueueCalls).isEmpty()
      assertThat(source.playCalls).isEmpty()
    }

  @Test
  fun `queueing the whole album before it has loaded touches nothing`() = runTest(dispatcher) {
    val source = loadedAlbum()
    val vm = warm(source)
    advanceUntilIdle()

    vm.enqueueAll()
    vm.playAllNext()
    advanceUntilIdle()

    assertThat(source.enqueueCalls).isEmpty()
    assertThat(source.playNextCalls).isEmpty()
  }

  private fun loadedAlbum() = FakeAlbumSource().apply {
    albumsById["a"] = album("a", "First", 1)
    setSongs("a", listOf(song("s1", "One", "a", 1), song("s2", "Two", "a", 1), song("s3", "Three", "a", 1)))
  }

  @Test
  fun `a shuffle plays the whole album from its start, in another order`() = runTest(dispatcher) {
    val fake = FakeAlbumSource()
    val songs = (1..60).map { song("s$it", "Track $it", "a1", 1) }
    fake.albumsById["a1"] = album("a1", "Correct Album", 1)
    fake.setSongs("a1", songs)
    val vm = warm(fake)
    vm.shuffle()
    vm.load("a1")
    advanceUntilIdle()
    // Before there was an album there was nothing to shuffle.
    assertThat(fake.playCalls).isEmpty()

    vm.shuffle()
    advanceUntilIdle()

    val (ids, start) = fake.playCalls.single()
    assertThat(start).isZero
    assertThat(ids).containsExactlyInAnyOrderElementsOf(songs.map { it.id })
    assertThat(ids).isNotEqualTo(songs.map { it.id })
  }
}
