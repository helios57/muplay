package io.github.helios57.muplay.library

import io.github.helios57.muplay.database.ShuffleRepository
import io.github.helios57.muplay.database.SyncFailure
import io.github.helios57.muplay.database.SyncProgress
import io.github.helios57.muplay.database.SyncState
import io.github.helios57.muplay.database.dao.MirrorReplacement
import io.github.helios57.muplay.model.Album
import io.github.helios57.muplay.model.Artist
import io.github.helios57.muplay.model.LibraryRole
import io.github.helios57.muplay.model.MusicLibrary
import io.github.helios57.muplay.model.SearchResults
import io.github.helios57.muplay.model.ShuffleResult
import io.github.helios57.muplay.model.Song
import io.github.helios57.muplay.network.SubsonicErrorException
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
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
 * Proves [LibraryViewModel]'s own forwarding: which library id reaches [LibrarySource.albums]/
 * [LibrarySource.search]/[LibrarySource.shuffle], in what order, and with what value.
 * `libraryContent` (unit-tested in [LibraryUiStateTest]) already proves the *rules*; nothing
 * there proves the *wiring* -- a swapped or hardcoded argument between the ViewModel and its
 * sources would still pass every one of those tests. Every fake here is hand-written:
 * `ConventionTest`'s "no mock framework is declared" rule leaves no other option, and each
 * assertion below is built to fail if the argument it names were swapped for another value the
 * fake also knows about, not merely if the call were skipped entirely.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModelTest {

  private val music = MusicLibrary(1, "Music", LibraryRole.MUSIC)
  private val books = MusicLibrary(2, "Audiobooks", LibraryRole.AUDIOBOOKS)

  private fun album(id: String, name: String, libraryId: Int) =
    Album(id, libraryId, name, "artist-1", "Test Artist", "al-$id", 3, 15)

  private fun song(id: String, title: String, libraryId: Int) =
    Song(id, libraryId, title, "album-1", "Test Album", "artist-1", "Test Artist", 1, null, 5, "mp3", null)

  /** Records every call it receives, distinctly per argument, so a test can assert the exact
   * value forwarded rather than merely that some call happened. */
  private class FakeLibrarySource(libraries: List<MusicLibrary> = emptyList()) : LibrarySource {
    override val libraries = MutableStateFlow(libraries)
    private val albumsByLibrary = mutableMapOf<Int, MutableStateFlow<List<Album>>>()

    fun setAlbums(libraryId: Int, albums: List<Album>) {
      albumsByLibrary.getOrPut(libraryId) { MutableStateFlow(emptyList()) }.value = albums
    }

    override fun albums(libraryId: Int): Flow<List<Album>> =
      albumsByLibrary.getOrPut(libraryId) { MutableStateFlow(emptyList()) }

    val searchCalls = mutableListOf<Triple<Int, String, Int>>()
    var searchResult = SearchResults(emptyList(), emptyList(), emptyList())

    /** When set, [search] parks on it -- lets a test observe what the screen shows *while* a
     *  search is in flight, which is where a stale result from the previous library shows up. */
    var searchGate: CompletableDeferred<Unit>? = null

    /** One answer per query, each released on its own, for the order two answers arrive in. */
    val searchAnswers = mutableMapOf<String, CompletableDeferred<SearchResults>>()

    override suspend fun search(libraryId: Int, query: String, limit: Int): SearchResults {
      searchCalls += Triple(libraryId, query, limit)
      searchGate?.await()
      return searchAnswers[query]?.await() ?: searchResult
    }

    val artistCalls = mutableListOf<Pair<Int, String>>()
    var artistAlbums: List<Album> = emptyList()
    var artistGate: CompletableDeferred<Unit>? = null
    override suspend fun albumsByArtist(libraryId: Int, artistId: String): List<Album> {
      artistCalls += libraryId to artistId
      artistGate?.await()
      return artistAlbums
    }

    val shuffleCalls = mutableListOf<Pair<Int, Int>>()
    var shuffleAnswer: () -> ShuffleResult = { ShuffleResult(emptyList(), discardedOutOfScope = 0) }
    override suspend fun shuffle(libraryId: Int, size: Int): ShuffleResult {
      shuffleCalls += libraryId to size
      return shuffleAnswer()
    }

    var syncCallCount = 0
    var syncAnswer: suspend () -> SyncState = { SyncState.UpToDate }
    override suspend fun syncIfStale(): SyncState {
      syncCallCount++
      return syncAnswer()
    }

    var playlistRefreshes = 0
    var playlistsAnswer: suspend () -> Unit = {}
    override suspend fun refreshPlaylists() {
      playlistRefreshes++
      playlistsAnswer()
    }

    /** Emitted to by a test standing in for "a different account just signed in". */
    override val signIns = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Writable, so a test can move it *while* [syncIfStale] is parked -- which is the only
     *  moment at which any value of it is true. */
    override val syncProgress = MutableStateFlow<SyncProgress>(SyncProgress.Idle)

    val coverArtCalls = mutableListOf<Pair<String, Int>>()
    override suspend fun coverArtUrl(coverArtId: String, sizePx: Int): String {
      coverArtCalls += coverArtId to sizePx
      return "cover:$coverArtId:$sizePx"
    }

    var ids: List<Int> = emptyList()
    override suspend fun allIds(): List<Int> = ids

    /**
     * The shared selection, resolved exactly as `LibrarySelection` resolves it: an explicit choice
     * only while that library still exists, else the first one. Resolving here rather than
     * returning the raw choice is what keeps this fake honest -- the production seam hands the
     * ViewModel a library that exists, and a fake that handed it a dangling id would let a
     * `libraryContent` fallback pass for behaviour the real app never exercises.
     */
    private val explicit = MutableStateFlow<Int?>(null)
    override val selectedLibraryId: Flow<Int?> =
      combine(this.libraries, explicit) { known, chosen ->
        known.firstOrNull { it.id == chosen }?.id ?: known.firstOrNull()?.id
      }

    override fun selectLibrary(id: Int) {
      explicit.value = id
    }

    /** Song **ids** and the start index, so a test can assert which queue was launched and from
     *  where -- not merely that something was played. */
    val enqueueCalls = mutableListOf<List<String>>()
    override suspend fun enqueue(songs: List<Song>) {
      enqueueCalls += songs.map { it.id }
    }

    val playNextCalls = mutableListOf<List<String>>()
    override suspend fun playNext(songs: List<Song>) {
      playNextCalls += songs.map { it.id }
    }

    val playCalls = mutableListOf<Pair<List<String>, Int>>()
    override suspend fun play(songs: List<Song>, startIndex: Int) {
      playCalls += songs.map { it.id } to startIndex
    }
  }

  private val dispatcher = StandardTestDispatcher()

  @BeforeEach
  fun setUp() = Dispatchers.setMain(dispatcher)

  @AfterEach
  fun tearDown() = Dispatchers.resetMain()

  /**
   * Constructs the view model and keeps [LibraryViewModel.uiState] warm for the rest of the test.
   * It is a `combine(...).stateIn(WhileSubscribed(...))`: with nothing collecting it, the
   * upstream flows never run at all and `.value` would sit at [LibraryUiState.Loading] forever --
   * `backgroundScope` (not a job the test has to join or cancel itself) is exactly
   * kotlinx-coroutines-test's tool for this.
   */
  private fun TestScope.warm(source: FakeLibrarySource): LibraryViewModel {
    val vm = LibraryViewModel(source)
    backgroundScope.launch { vm.uiState.collect {} }
    return vm
  }

  private fun content(vm: LibraryViewModel) = vm.uiState.value as LibraryUiState.Content

  /**
   * The wiring behind the first run's progress bar: what `SyncEngine` publishes has to reach the
   * screen *during* the sync, which is the only time it is true.
   *
   * `LibraryNoticeTest` proves what each progress value says and `SyncEngineTest` proves the engine
   * publishes them; neither would notice if this view model dropped the flow on the floor, which
   * is what it did before -- the screen's one motionless sentence was correct code doing nothing.
   */
  @Test
  fun `a running sync's progress reaches the screen while it is still running`() =
    runTest(dispatcher) {
      val fake = FakeLibrarySource(listOf(music))
      val parked = CompletableDeferred<Unit>()
      fake.syncAnswer = { parked.await(); SyncState.UpToDate }
      val vm = warm(fake)
      dispatcher.scheduler.advanceUntilIdle()

      // The mirror is empty and the sync from `init` is still in flight: this is the first-run
      // screen, and the empty state is what it renders.
      assertThat(content(vm).emptyReason)
        .isEqualTo(LibraryEmptyReason.Syncing(SyncProgress.Preparing))

      fake.syncProgress.value = SyncProgress.Reading(done = 3, total = 9)
      dispatcher.scheduler.advanceUntilIdle()

      assertThat(content(vm).emptyReason)
        .isEqualTo(LibraryEmptyReason.Syncing(SyncProgress.Reading(done = 3, total = 9)))

      parked.complete(Unit)
      dispatcher.scheduler.advanceUntilIdle()

      // And it stops claiming to be syncing once the sync is over, rather than leaving the last
      // progress value on screen.
      assertThat(content(vm).emptyReason).isEqualTo(LibraryEmptyReason.Empty)
    }

  @Test
  fun `selecting a library shows that library's own albums, not the previous selection's`() =
    runTest(dispatcher) {
      val fake = FakeLibrarySource(listOf(music, books))
      fake.setAlbums(1, listOf(album("a1", "Music Album", 1)))
      fake.setAlbums(2, listOf(album("a2", "Book Album", 2)))
      val vm = warm(fake)
      dispatcher.scheduler.advanceUntilIdle()

      assertThat(content(vm).albums.map { it.name }).containsExactly("Music Album")

      vm.selectLibrary(2)
      dispatcher.scheduler.advanceUntilIdle()

      // Not "contains" and not the un-ordered form: a swapped id would still show library 1's
      // album here, which is exactly what this line is built to catch.
      assertThat(content(vm).selectedLibraryId).isEqualTo(2)
      assertThat(content(vm).albums.map { it.name }).containsExactly("Book Album")
    }

  @Test
  fun `album order from the mirror is preserved, not resorted`() = runTest(dispatcher) {
    // Order is a property here: a stray sortedBy{name} would turn this Zebra-Apple-Mango list
    // into Apple-Mango-Zebra and every other assertion in this class (which all happen to use
    // already-sorted fixtures) would stay green.
    val fake = FakeLibrarySource(listOf(music))
    fake.setAlbums(1, listOf(album("a1", "Zebra", 1), album("a2", "Apple", 1), album("a3", "Mango", 1)))
    val vm = warm(fake)
    dispatcher.scheduler.advanceUntilIdle()

    assertThat(content(vm).albums.map { it.name }).containsExactly("Zebra", "Apple", "Mango")
  }

  @Test
  fun `the first library is selected automatically when nothing has been chosen`() = runTest(dispatcher) {
    val fake = FakeLibrarySource(listOf(music, books))
    fake.setAlbums(1, listOf(album("a1", "Music Album", 1)))
    fake.setAlbums(2, listOf(album("a2", "Book Album", 2)))
    val vm = warm(fake)
    dispatcher.scheduler.advanceUntilIdle()

    assertThat(content(vm).selectedLibraryId).isEqualTo(1)
    assertThat(content(vm).albums.map { it.name }).containsExactly("Music Album")
  }

  @Test
  fun `switching the selected library clears the previous library's search text, results and shuffle`() =
    runTest(dispatcher) {
      val fake = FakeLibrarySource(listOf(music, books))
      fake.setAlbums(1, listOf(album("a1", "Music Album", 1)))
      fake.setAlbums(2, listOf(album("a2", "Book Album", 2)))
      fake.searchResult = SearchResults(emptyList(), listOf(album("a9", "Found It", 1)), emptyList())
      fake.shuffleAnswer = { ShuffleResult(listOf(song("s1", "Shuffled Track", 1)), discardedOutOfScope = 0) }
      val vm = warm(fake)
      dispatcher.scheduler.advanceUntilIdle()

      vm.search("found")
      vm.shuffle()
      dispatcher.scheduler.advanceUntilIdle()
      assertThat(content(vm).query).isEqualTo("found")
      assertThat(content(vm).albums.map { it.name }).containsExactly("Found It")
      assertThat(content(vm).shuffled.map { it.title }).containsExactly("Shuffled Track")

      vm.selectLibrary(2)
      dispatcher.scheduler.advanceUntilIdle()

      assertThat(content(vm).query).isEqualTo("")
      assertThat(content(vm).shuffled).isEmpty()
      // Back to library 2's own full list, not the stale search result carried over from library 1.
      assertThat(content(vm).albums.map { it.name }).containsExactly("Book Album")
    }

  @Test
  fun `a library chosen on another tab clears what was found in the one before`() =
    runTest(dispatcher) {
      val fake = FakeLibrarySource(listOf(music, books))
      fake.setAlbums(2, listOf(album("a2", "Book Album", 2)))
      fake.searchResult = SearchResults(emptyList(), listOf(album("a9", "Found It", 1)), emptyList())
      fake.shuffleAnswer = { ShuffleResult(listOf(song("s1", "Shuffled Track", 1)), discardedOutOfScope = 0) }
      val vm = warm(fake)
      dispatcher.scheduler.advanceUntilIdle()
      vm.search("found")
      vm.shuffle()
      dispatcher.scheduler.advanceUntilIdle()
      assertThat(content(vm).albums.map { it.name }).containsExactly("Found It")

      // The folders tab, say. The selection is shared, and this view model is not told.
      fake.selectLibrary(2)
      dispatcher.scheduler.advanceUntilIdle()

      assertThat(content(vm).query).isEmpty()
      assertThat(content(vm).shuffled).isEmpty()
      assertThat(content(vm).albums.map { it.name }).containsExactly("Book Album")
    }

  @Test
  fun `what was typed before there was a library is searched for in the first one`() =
    runTest(dispatcher) {
      val fake = FakeLibrarySource()
      val vm = warm(fake)
      dispatcher.scheduler.advanceUntilIdle()
      vm.search("abba")
      dispatcher.scheduler.advanceUntilIdle()
      assertThat(fake.searchCalls).isEmpty()

      fake.libraries.value = listOf(music)
      dispatcher.scheduler.advanceUntilIdle()

      assertThat(content(vm).query).isEqualTo("abba")
      assertThat(fake.searchCalls).containsExactly(Triple(1, "abba", 50))
    }

  @Test
  fun `a search made while the library was still coming in is answered again once it is in`() =
    runTest(dispatcher) {
      val fake = FakeLibrarySource(listOf(music))
      val synced = CompletableDeferred<SyncState>()
      fake.syncAnswer = { synced.await() }
      val vm = warm(fake)
      dispatcher.scheduler.advanceUntilIdle()
      vm.search("abba")
      dispatcher.scheduler.advanceUntilIdle()
      assertThat(content(vm).albums).isEmpty()

      fake.searchResult = SearchResults(emptyList(), listOf(album("a1", "Arrival", 1)), emptyList())
      synced.complete(SyncState.Synced(mapOf(1 to MirrorReplacement(0, 1, 0, 1, 0, 1)), refused = emptyMap()))
      dispatcher.scheduler.advanceUntilIdle()

      assertThat(content(vm).albums.map { it.name }).containsExactly("Arrival")
      assertThat(content(vm).query).isEqualTo("abba")
    }

  @Test
  fun `a sync that ends does not close the artist that was opened from the results`() =
    runTest(dispatcher) {
      val source = FakeLibrarySource(listOf(music))
      source.artistAlbums = listOf(album("a7", "Arrival", 1))
      val vm = searched(source)
      vm.openArtist(content(vm).found!!.artists[1])
      advanceUntilIdle()

      source.syncAnswer = { SyncState.Synced(mapOf(1 to MirrorReplacement(0, 1, 0, 1, 0, 1)), refused = emptyMap()) }
      vm.refresh()
      advanceUntilIdle()

      assertThat(content(vm).found!!.artist!!.name).isEqualTo("Two Artist")
      assertThat(content(vm).albums.map { it.name }).containsExactly("Arrival")
    }

  @Test
  fun `the library selector shows every library the mirror holds, exactly, in the mirror's order`() =
    runTest(dispatcher) {
      // N-2, at the layer above LibraryUiStateTest's own version of this: a mutation applied in
      // the view model (dropping, truncating or re-sorting what it hands `libraryContent`) is not
      // caught by a test of the pure builder, and vice versa -- a mutation proves only the layer
      // it is applied at.
      //
      // Two view models over two sources whose library order is opposite, for the same reason
      // LibraryUiStateTest gives: one order alone is satisfied by a sort.
      val asGiven = warm(FakeLibrarySource(listOf(music, books)))
      dispatcher.scheduler.advanceUntilIdle()
      assertThat(content(asGiven).libraries).containsExactly(music, books)

      val theOtherWayRound = warm(FakeLibrarySource(listOf(books, music)))
      dispatcher.scheduler.advanceUntilIdle()
      assertThat(content(theOtherWayRound).libraries).containsExactly(books, music)
    }

  @Test
  fun `the shuffled track order reaches the screen unresorted`() = runTest(dispatcher) {
    // N-5. Every shuffle fixture in this class held one song, and order over a one-element list is
    // not observable. This is the play order the user reads under "Shuffled".
    val fake = FakeLibrarySource(listOf(music))
    fake.shuffleAnswer = {
      ShuffleResult(
        listOf(song("s3", "Zebra", 1), song("s1", "Apple", 1), song("s2", "Mango", 1)),
        discardedOutOfScope = 0,
      )
    }
    val vm = warm(fake)
    dispatcher.scheduler.advanceUntilIdle()

    vm.shuffle()
    dispatcher.scheduler.advanceUntilIdle()

    assertThat(content(vm).shuffled.map { it.title }).containsExactly("Zebra", "Apple", "Mango")
  }

  @Test
  fun `search results reach the screen in the order the search returned them`() = runTest(dispatcher) {
    val fake = FakeLibrarySource(listOf(music))
    fake.searchResult = SearchResults(
      emptyList(),
      listOf(album("a1", "Zebra", 1), album("a2", "Apple", 1), album("a3", "Mango", 1)),
      emptyList(),
    )
    val vm = warm(fake)
    dispatcher.scheduler.advanceUntilIdle()

    vm.search("a")
    dispatcher.scheduler.advanceUntilIdle()

    assertThat(content(vm).albums.map { it.name }).containsExactly("Zebra", "Apple", "Mango")
  }

  @Test
  fun `a library switch drops the previous library's search results before the new search returns`() =
    runTest(dispatcher) {
      // N-5. `selectLibrary` drops the last answer as well as the query, and the blank query hides
      // the first of those from every settled-state assertion: `libraryContent` shows the browse
      // list either way.
      //
      // It is not cosmetic. `search()` sets the query synchronously and the results
      // asynchronously, so the first frame after switching library and typing renders whatever
      // answer is still held -- library 1's hits, under library 2's chip. Observed here by
      // parking the second search inside the fake.
      val fake = FakeLibrarySource(listOf(music, books))
      fake.setAlbums(1, listOf(album("a1", "Music Album", 1)))
      fake.setAlbums(2, listOf(album("a2", "Book Album", 2)))
      fake.searchResult = SearchResults(emptyList(), listOf(album("a9", "Library One Hit", 1)), emptyList())
      val vm = warm(fake)
      dispatcher.scheduler.advanceUntilIdle()

      vm.search("hit")
      dispatcher.scheduler.advanceUntilIdle()
      assertThat(content(vm).albums.map { it.name }).containsExactly("Library One Hit")

      vm.selectLibrary(2)
      // Settled between the two actions, as two taps on a device are: `currentLibraryId()` reads
      // `uiState.value`, which lags `selectedLibraryId` by one `combine` emission, so a switch and
      // a search issued inside one dispatcher turn would scope the search to the *old* library.
      // Not this test's subject (and unreachable from the UI, where the two are separate taps) --
      // asserted below at the value it must have so that it cannot drift here unnoticed.
      dispatcher.scheduler.advanceUntilIdle()

      val gate = CompletableDeferred<Unit>()
      fake.searchGate = gate
      vm.search("hit")
      dispatcher.scheduler.advanceUntilIdle()

      // The search for library 2 is issued and parked. Nothing from library 1 may be on screen.
      assertThat(fake.searchCalls.last()).isEqualTo(Triple(2, "hit", 50))
      assertThat(content(vm).albums.map { it.name }).containsExactly("Book Album")

      gate.complete(Unit)
      dispatcher.scheduler.advanceUntilIdle()
      assertThat(content(vm).albums.map { it.name }).containsExactly("Library One Hit")
    }

  @Test
  fun `searching forwards the exact query and the currently selected library, not a stale or swapped one`() =
    runTest(dispatcher) {
      val fake = FakeLibrarySource(listOf(music, books))
      val vm = warm(fake)
      dispatcher.scheduler.advanceUntilIdle()
      vm.selectLibrary(2)
      dispatcher.scheduler.advanceUntilIdle()

      vm.search("abc")
      dispatcher.scheduler.advanceUntilIdle()
      assertThat(fake.searchCalls.last()).isEqualTo(Triple(2, "abc", 50))

      vm.search("xyz")
      dispatcher.scheduler.advanceUntilIdle()
      // A second, different call: proves the query is read fresh each time, not cached or
      // ignored after the first search.
      assertThat(fake.searchCalls.last()).isEqualTo(Triple(2, "xyz", 50))
    }

  @Test
  fun `a slow answer to an older query cannot replace the answer to a newer one`() =
    runTest(dispatcher) {
      val fake = FakeLibrarySource(listOf(music))
      val slow = CompletableDeferred<SearchResults>()
      fake.searchAnswers["yes"] = slow
      fake.searchAnswers["yesterday"] =
        CompletableDeferred(SearchResults(emptyList(), listOf(album("new", "Yesterday", 1)), emptyList()))
      val vm = warm(fake)
      dispatcher.scheduler.advanceUntilIdle()

      vm.search("yes")
      dispatcher.scheduler.advanceUntilIdle()
      vm.search("yesterday")
      dispatcher.scheduler.advanceUntilIdle()
      slow.complete(SearchResults(emptyList(), listOf(album("old", "Yes", 1)), emptyList()))
      dispatcher.scheduler.advanceUntilIdle()

      assertThat(fake.searchCalls.map { it.second }).containsExactly("yes", "yesterday")
      assertThat(content(vm).albums.map { it.name }).containsExactly("Yesterday")
    }

  @Test
  fun `typing a word searches once, for the word`() = runTest(dispatcher) {
    val fake = FakeLibrarySource(listOf(music))
    val vm = warm(fake)
    dispatcher.scheduler.advanceUntilIdle()

    for (typed in listOf("a", "ab", "abb", "abba")) {
      vm.search(typed)
      dispatcher.scheduler.advanceTimeBy(50)
    }
    dispatcher.scheduler.runCurrent()
    // The letters are on the screen at once; it is only the searching that waits.
    assertThat(content(vm).query).isEqualTo("abba")
    assertThat(fake.searchCalls).isEmpty()

    dispatcher.scheduler.advanceUntilIdle()
    assertThat(fake.searchCalls.map { it.second }).containsExactly("abba")
  }

  @Test
  fun `clearing the search box while its search is running brings the library back for good`() =
    runTest(dispatcher) {
      val fake = FakeLibrarySource(listOf(music))
      fake.setAlbums(1, listOf(album("a1", "Music Album", 1)))
      val slow = CompletableDeferred<SearchResults>()
      fake.searchAnswers["abc"] = slow
      val vm = warm(fake)
      dispatcher.scheduler.advanceUntilIdle()
      vm.search("abc")
      dispatcher.scheduler.advanceUntilIdle()

      vm.search("")
      slow.complete(SearchResults(emptyList(), listOf(album("a9", "Late", 1)), emptyList()))
      dispatcher.scheduler.advanceUntilIdle()
      // And nothing of it is waiting for the next letter either.
      vm.search("n")
      dispatcher.scheduler.runCurrent()

      assertThat(content(vm).albums.map { it.name }).containsExactly("Music Album")
    }

  // ---- What a search found, played --------------------------------------------------------------

  private fun TestScope.searched(source: FakeLibrarySource): LibraryViewModel {
    source.searchResult = SearchResults(
      artists = listOf(artist("ar1", "One Artist"), artist("ar2", "Two Artist")),
      albums = listOf(album("a9", "Found Album", 1)),
      songs = listOf(song("s1", "One", 1), song("s2", "Two", 1), song("s3", "Three", 1)),
    )
    val vm = warm(source)
    advanceUntilIdle()
    vm.search("o")
    advanceUntilIdle()
    return vm
  }

  private fun artist(id: String, name: String) = Artist(id, 1, name, null, 1)

  @Test
  fun `a title that was found is on the screen and plays from the row that was tapped`() =
    runTest(dispatcher) {
      val source = FakeLibrarySource(listOf(music))
      val vm = searched(source)
      assertThat(content(vm).found!!.songs.map { it.title }).containsExactly("One", "Two", "Three")

      vm.playFound(2)
      vm.playFound(0)
      advanceUntilIdle()

      assertThat(source.playCalls)
        .containsExactly(listOf("s1", "s2", "s3") to 2, listOf("s1", "s2", "s3") to 0)
    }

  @Test
  fun `queueing a found song queues that one song and starts nothing`() = runTest(dispatcher) {
    val source = FakeLibrarySource(listOf(music))
    val vm = searched(source)

    vm.enqueueFound(1)
    vm.playFoundNext(2)
    advanceUntilIdle()

    assertThat(source.enqueueCalls).containsExactly(listOf("s2"))
    assertThat(source.playNextCalls).containsExactly(listOf("s3"))
    assertThat(source.playCalls).isEmpty()
  }

  @Test
  fun `a tap on a row a newer search no longer has does nothing`() = runTest(dispatcher) {
    val source = FakeLibrarySource(listOf(music))
    val vm = searched(source)
    // Not one of the three rows, at either end.
    for (index in listOf(-1, 3)) {
      vm.playFound(index)
      vm.enqueueFound(index)
      vm.playFoundNext(index)
    }
    vm.search("")
    advanceUntilIdle()

    vm.playFound(0)
    vm.enqueueFound(0)
    vm.playFoundNext(0)
    advanceUntilIdle()
    // And with no library on the screen at all.
    LibraryViewModel(source).playFound(0)
    advanceUntilIdle()

    assertThat(source.playCalls).isEmpty()
    assertThat(source.enqueueCalls + source.playNextCalls).isEmpty()
  }

  @Test
  fun `opening a found artist shows their albums, and closing it brings the results back`() =
    runTest(dispatcher) {
      val source = FakeLibrarySource(listOf(music))
      source.artistAlbums = listOf(album("a7", "Arrival", 1))
      val vm = searched(source)

      vm.openArtist(content(vm).found!!.artists[1])
      advanceUntilIdle()
      assertThat(source.artistCalls).containsExactly(1 to "ar2")
      assertThat(content(vm).albums.map { it.name }).containsExactly("Arrival")
      assertThat(content(vm).found!!.artist!!.name).isEqualTo("Two Artist")

      vm.closeArtist()
      advanceUntilIdle()
      assertThat(content(vm).albums.map { it.name }).containsExactly("Found Album")
      assertThat(content(vm).found!!.songs).hasSize(3)
      // One search for all of that: going back is not asking again.
      assertThat(source.searchCalls).hasSize(1)
    }

  @Test
  fun `an artist whose albums arrive after a newer search does not replace its results`() =
    runTest(dispatcher) {
      val source = FakeLibrarySource(listOf(music))
      source.artistAlbums = listOf(album("a7", "Arrival", 1))
      val gate = CompletableDeferred<Unit>()
      source.artistGate = gate
      val vm = searched(source)
      vm.openArtist(content(vm).found!!.artists[1])
      advanceUntilIdle()

      vm.search("something else")
      advanceUntilIdle()
      gate.complete(Unit)
      advanceUntilIdle()

      assertThat(content(vm).found!!.artist).isNull()
      assertThat(content(vm).albums.map { it.name }).containsExactly("Found Album")
    }

  @Test
  fun `closing an artist after the search was cleared does not bring the search back`() =
    runTest(dispatcher) {
      val source = FakeLibrarySource(listOf(music))
      val vm = searched(source)
      val artist = content(vm).found!!.artists[0]
      vm.search("")

      vm.closeArtist()
      vm.openArtist(artist)
      advanceUntilIdle()

      assertThat(content(vm).found).isNull()
      assertThat(source.artistCalls).isEmpty()
    }

  @Test
  fun `a blank query clears the search results without calling search again`() = runTest(dispatcher) {
    val fake = FakeLibrarySource(listOf(music))
    fake.setAlbums(1, listOf(album("a1", "Music Album", 1)))
    fake.searchResult = SearchResults(emptyList(), listOf(album("a9", "Found It", 1)), emptyList())
    val vm = warm(fake)
    dispatcher.scheduler.advanceUntilIdle()

    vm.search("abc")
    dispatcher.scheduler.advanceUntilIdle()
    assertThat(fake.searchCalls).hasSize(1)

    vm.search("")
    dispatcher.scheduler.advanceUntilIdle()
    assertThat(fake.searchCalls).hasSize(1)
    assertThat(content(vm).albums.map { it.name }).containsExactly("Music Album")
  }

  @Test
  fun `shuffle forwards the exact selected library id and the default shuffle size`() = runTest(dispatcher) {
    val fake = FakeLibrarySource(listOf(music, books))
    fake.shuffleAnswer = { ShuffleResult(listOf(song("s1", "Track 1", 2)), discardedOutOfScope = 3) }
    val vm = warm(fake)
    dispatcher.scheduler.advanceUntilIdle()
    vm.selectLibrary(2)
    dispatcher.scheduler.advanceUntilIdle()

    vm.shuffle()
    dispatcher.scheduler.advanceUntilIdle()

    // ShuffleRepository.DEFAULT_SHUFFLE_SIZE, not a re-typed literal: a mutation that hardcodes
    // some other size here still reads as "a number was passed" to a weaker assertion.
    assertThat(fake.shuffleCalls.last()).isEqualTo(2 to ShuffleRepository.DEFAULT_SHUFFLE_SIZE)
    assertThat(content(vm).shuffled.map { it.title }).containsExactly("Track 1")
    assertThat(content(vm).discardedOutOfScope).isEqualTo(3)
  }

  @Test
  fun `a shuffle failure clears the result rather than keeping a stale one or crashing`() = runTest(dispatcher) {
    val fake = FakeLibrarySource(listOf(music))
    fake.shuffleAnswer = { throw IOException("boom") }
    val vm = warm(fake)
    dispatcher.scheduler.advanceUntilIdle()

    vm.shuffle()
    dispatcher.scheduler.advanceUntilIdle()

    assertThat(content(vm).shuffled).isEmpty()
    assertThat(content(vm).discardedOutOfScope).isEqualTo(0)
  }

  @Test
  fun `actions fall back to the mirror's own known library ids when no library is selected yet`() =
    runTest(dispatcher) {
      // libraries is empty, so uiState is NoLibraries, not Content -- currentLibraryId's
      // `(uiState.value as? Content)?.selectedLibraryId` guard cannot supply an id here, and only
      // allIds().firstOrNull() can. A hardcoded fallback (or none at all) would either call
      // shuffle with the wrong library or never call it.
      val fake = FakeLibrarySource(emptyList())
      fake.ids = listOf(7)
      val vm = warm(fake)
      dispatcher.scheduler.advanceUntilIdle()

      vm.shuffle()
      dispatcher.scheduler.advanceUntilIdle()

      assertThat(fake.shuffleCalls.last().first).isEqualTo(7)
    }

  @Test
  fun `an up-to-date sync leaves no message`() = runTest(dispatcher) {
    val fake = FakeLibrarySource(listOf(music)).apply { syncAnswer = { SyncState.UpToDate } }
    val vm = warm(fake)
    dispatcher.scheduler.advanceUntilIdle()

    assertThat(content(vm).syncMessage).isNull()
  }

  @Test
  fun `signing in again syncs again, because this screen outlives the account it first synced`() =
    runTest(dispatcher) {
      // `NavDisplay` keeps this view model at activity scope, so after Settings -> Sign out ->
      // sign in as somebody else it is the same instance, whose `init` sync ran for the old
      // account. Without this the new account's library stayed empty until a manual Refresh.
      val fake = FakeLibrarySource(listOf(music))
      warm(fake)
      dispatcher.scheduler.advanceUntilIdle()
      assertThat(fake.syncCallCount).isEqualTo(1)

      fake.signIns.emit(Unit)
      dispatcher.scheduler.advanceUntilIdle()

      assertThat(fake.syncCallCount).isEqualTo(2)
    }

  @Test
  fun `another account does not find the search and the shuffle of the one before it`() =
    runTest(dispatcher) {
      val fake = FakeLibrarySource(listOf(music)).apply {
        searchResult = SearchResults(emptyList(), emptyList(), listOf(song("s1", "One", 1)))
        shuffleAnswer = { ShuffleResult(listOf(song("s2", "Two", 1)), discardedOutOfScope = 0) }
      }
      val vm = warm(fake)
      dispatcher.scheduler.advanceUntilIdle()
      vm.shuffle()
      vm.search("abba")
      dispatcher.scheduler.advanceUntilIdle()
      assertThat(content(vm).query).isEqualTo("abba")
      assertThat(content(vm).found).isNotNull
      assertThat(content(vm).shuffled).isNotEmpty

      fake.signIns.emit(Unit)
      dispatcher.scheduler.advanceUntilIdle()

      assertThat(content(vm).query).isEmpty()
      assertThat(content(vm).found).isNull()
      assertThat(content(vm).shuffled).isEmpty()
    }

  @Test
  fun `a library the server would not let this account read is named, not silently empty`() =
    runTest(dispatcher) {
      val fake = FakeLibrarySource(listOf(music)).apply {
        syncAnswer = {
          SyncState.Synced(
            libraries = mapOf(1 to MirrorReplacement(0, 1, 0, 1, 0, 1)),
            refused = mapOf(2 to "Library 2 not found or not accessible"),
          )
        }
      }
      val vm = warm(fake)
      dispatcher.scheduler.advanceUntilIdle()

      assertThat(content(vm).syncMessage).contains("Library 2 not found or not accessible")
    }

  @Test
  fun `a completed reconcile leaves no message`() = runTest(dispatcher) {
    val fake = FakeLibrarySource(listOf(music)).apply {
      syncAnswer = { SyncState.Synced(mapOf(1 to MirrorReplacement(0, 1, 0, 1, 0, 1)), refused = emptyMap()) }
    }
    val vm = warm(fake)
    dispatcher.scheduler.advanceUntilIdle()

    assertThat(content(vm).syncMessage).isNull()
  }

  @Test
  fun `a scan in progress names the Refresh control by the screen's own label, not a promise nothing keeps`() =
    runTest(dispatcher) {
      val fake = FakeLibrarySource(listOf(music)).apply { syncAnswer = { SyncState.ScanInProgress } }
      val vm = warm(fake)
      dispatcher.scheduler.advanceUntilIdle()

      val message = content(vm).syncMessage
      assertThat(message).isNotNull()
      // The exact string LibraryScreen's Refresh button carries (REFRESH_LABEL), not a re-typed
      // copy that could drift from it -- and specifically not the old, never-kept "will update
      // shortly" promise this replaced. See "Why there is a Refresh action" in this task's brief.
      assertThat(message).contains(REFRESH_LABEL)
      assertThat(message).doesNotContain("will update shortly")
    }

  @Test
  fun `an unreachable server reports failure without naming a control that cannot fix it`() =
    runTest(dispatcher) {
      val fake = FakeLibrarySource(listOf(music)).apply { syncAnswer = { SyncState.Failed(IOException("down")) } }
      val vm = warm(fake)
      dispatcher.scheduler.advanceUntilIdle()

      // No mirror was ever synced here, so the message must not offer one. It used to, always.
      assertThat(content(vm).syncMessage).isEqualTo("Could not reach the server.")
    }

  @Test
  fun `a changed password is not reported as an unreachable server`() = runTest(dispatcher) {
    // Every SyncState.Failed used to render one sentence, so a user whose password had changed on
    // the server was told to check a connection that was working.
    val fake = FakeLibrarySource(listOf(music)).apply {
      syncAnswer = { SyncState.Failed(SubsonicErrorException(40, "Wrong username or password")) }
    }
    val vm = warm(fake)
    dispatcher.scheduler.advanceUntilIdle()

    val message = content(vm).syncMessage
    assertThat(message).contains("sign in")
    assertThat(message).doesNotContain("Could not reach")
  }

  @Test
  fun `an empty library behind a failed sync blames the sync rather than the library`() =
    runTest(dispatcher) {
      // The typo'd-URL case: nothing synced, so "Nothing here yet." would describe a library the
      // app has never successfully looked at.
      val fake = FakeLibrarySource(listOf(music)).apply {
        syncAnswer = { SyncState.Failed(IOException("down")) }
      }
      val vm = warm(fake)
      dispatcher.scheduler.advanceUntilIdle()

      assertThat(content(vm).emptyReason)
        .isEqualTo(LibraryEmptyReason.SyncFailed(SyncFailure.Unreachable))
    }

  @Test
  fun `a shuffle that throws says so instead of rendering an empty shuffle`() = runTest(dispatcher) {
    // The defect: `runCatching { .. }.getOrElse { ShuffleResult(emptyList(), 0) }` turned a
    // failure into a legitimate-looking empty success, which the screen draws as nothing at all.
    val fake = FakeLibrarySource(listOf(music)).apply {
      setAlbums(1, listOf(album("a1", "Music Album", 1)))
      shuffleAnswer = { throw IOException("server asleep") }
    }
    val vm = warm(fake)
    dispatcher.scheduler.advanceUntilIdle()

    vm.shuffle()
    dispatcher.scheduler.advanceUntilIdle()

    assertThat(content(vm).syncMessage).contains("Shuffle")
  }

  @Test
  fun `a shuffle that succeeds after one that failed clears the failure`() = runTest(dispatcher) {
    val fake = FakeLibrarySource(listOf(music)).apply {
      setAlbums(1, listOf(album("a1", "Music Album", 1)))
      shuffleAnswer = { throw IOException("server asleep") }
    }
    val vm = warm(fake)
    dispatcher.scheduler.advanceUntilIdle()
    vm.shuffle()
    dispatcher.scheduler.advanceUntilIdle()
    assertThat(content(vm).syncMessage).isNotNull()

    fake.shuffleAnswer = { ShuffleResult(listOf(song("s1", "Track 1", 1)), discardedOutOfScope = 0) }
    vm.shuffle()
    dispatcher.scheduler.advanceUntilIdle()

    assertThat(content(vm).syncMessage).isNull()
  }

  @Test
  fun `the playlists are brought up to date after a sync, whether or not it found anything`() =
    runTest(dispatcher) {
      // So that their tab opens on what is current. Not only after a changed library: editing a
      // playlist is not a scan, and the sync has nothing to report about it.
      val source = FakeLibrarySource(listOf(music))
      warm(source)
      advanceUntilIdle()

      assertThat(source.playlistRefreshes).isEqualTo(1)
    }

  @Test
  fun `the sync is over when it is over, not when the playlists are in`() = runTest(dispatcher) {
    val source = FakeLibrarySource(listOf(music))
    source.playlistsAnswer = { awaitCancellation() }
    val vm = warm(source)
    advanceUntilIdle()
    assertThat(content(vm).syncMessage).isNull()

    source.playlistsAnswer = { throw IOException("gone") }
    vm.refresh()
    advanceUntilIdle()
    assertThat(content(vm).syncMessage).isNull()
  }

  @Test
  fun `a server the sync could not reach is not asked for playlists as well`() = runTest(dispatcher) {
    val source = FakeLibrarySource(listOf(music))
    source.syncAnswer = { SyncState.Failed(IOException("gone")) }
    warm(source)
    advanceUntilIdle()

    assertThat(source.playlistRefreshes).isZero
  }

  @Test
  fun `refresh calls syncIfStale exactly once on init and once per explicit call, never from browsing`() =
    runTest(dispatcher) {
      val fake = FakeLibrarySource(listOf(music, books))
      fake.setAlbums(1, listOf(album("a1", "Music Album", 1)))
      fake.setAlbums(2, listOf(album("a2", "Book Album", 2)))
      val vm = warm(fake)
      dispatcher.scheduler.advanceUntilIdle()
      assertThat(fake.syncCallCount).isEqualTo(1)

      vm.selectLibrary(2)
      vm.search("x")
      vm.shuffle()
      dispatcher.scheduler.advanceUntilIdle()
      assertThat(fake.syncCallCount).isEqualTo(1)

      vm.refresh()
      dispatcher.scheduler.advanceUntilIdle()
      assertThat(fake.syncCallCount).isEqualTo(2)
    }

  @Test
  fun `a syncing message is shown while the check is in flight, before it resolves`() = runTest(dispatcher) {
    val gate = CompletableDeferred<SyncState>()
    val fake = FakeLibrarySource(listOf(music)).apply { syncAnswer = { gate.await() } }
    val vm = warm(fake)
    dispatcher.scheduler.advanceUntilIdle()

    // The coroutine is parked on `gate`, having already set the syncing message -- proves the
    // two-phase sequence (syncing, then the resolved outcome) rather than only the end state.
    assertThat(content(vm).syncMessage).isEqualTo("Checking the server for changes…")

    gate.complete(SyncState.UpToDate)
    dispatcher.scheduler.advanceUntilIdle()

    assertThat(content(vm).syncMessage).isNull()
  }

  @Test
  fun `coverArtUrl forwards the exact art id and size it is given, not a swapped or hardcoded pair`() =
    runTest(dispatcher) {
      val fake = FakeLibrarySource(listOf(music))
      val vm = warm(fake)
      dispatcher.scheduler.advanceUntilIdle()

      val first = vm.coverArtUrl("al-abc", 64)
      val second = vm.coverArtUrl("al-xyz", 256)

      assertThat(fake.coverArtCalls).containsExactly("al-abc" to 64, "al-xyz" to 256)
      assertThat(first).isEqualTo("cover:al-abc:64")
      assertThat(second).isEqualTo("cover:al-xyz:256")
    }

  /**
   * The shuffle result, from the row that was tapped.
   *
   * Two disjoint observations of the index, because one is exactly the defect this project keeps
   * finding: `playShuffled(0)` and a `startIndex` hardcoded to 0 are indistinguishable from a
   * single case, and the symptom -- every tap on a shuffle list playing the first track -- is one
   * a user meets immediately.
   */
  @Test
  fun `playing a shuffled row launches the shuffle result from that row`() = runTest(dispatcher) {
    val source = FakeLibrarySource(listOf(music))
    source.shuffleAnswer = {
      ShuffleResult(
        listOf(song("s1", "One", 1), song("s2", "Two", 1), song("s3", "Three", 1)),
        discardedOutOfScope = 0,
      )
    }
    val vm = warm(source)
    // Before `shuffle()`: `currentLibraryId()` reads `uiState`, which is still `Loading` until the
    // library flow has combined, and a shuffle launched then returns without asking the source.
    advanceUntilIdle()
    vm.shuffle()
    advanceUntilIdle()

    vm.playShuffled(0)
    advanceUntilIdle()
    assertThat(source.playCalls).containsExactly(listOf("s1", "s2", "s3") to 0)

    vm.playShuffled(2)
    advanceUntilIdle()
    assertThat(source.playCalls)
      .containsExactly(listOf("s1", "s2", "s3") to 0, listOf("s1", "s2", "s3") to 2)
  }

  /**
   * The whole shuffle, not just the tapped song. A launcher handed one song would play that track
   * and stop, which is the difference between a shuffle and a single -- and it is invisible to any
   * assertion that only checks the start index.
   */
  @Test
  fun `playing a shuffled row launches the whole queue, not the one song`() = runTest(dispatcher) {
    val source = FakeLibrarySource(listOf(music))
    source.shuffleAnswer = {
      ShuffleResult(listOf(song("s1", "One", 1), song("s2", "Two", 1)), discardedOutOfScope = 0)
    }
    val vm = warm(source)
    // Before `shuffle()`: `currentLibraryId()` reads `uiState`, which is still `Loading` until the
    // library flow has combined, and a shuffle launched then returns without asking the source.
    advanceUntilIdle()
    vm.shuffle()
    advanceUntilIdle()

    vm.playShuffled(1)
    advanceUntilIdle()

    assertThat(source.playCalls.single().first).containsExactly("s1", "s2")
  }

  // ---- queueing a shuffled row --------------------------------------------------------------
  //
  // The shuffle list was the one track list in this app whose rows could only be played. Every
  // other list -- album, playlist, folder -- has offered the two queue edits since the control was
  // written, and a row that behaves differently from every visually identical row above it is the
  // kind of inconsistency a user reads as a bug in the app rather than a decision.

  @Test
  fun `queueing a shuffled row queues that one track and starts nothing`() = runTest(dispatcher) {
    val source = FakeLibrarySource(listOf(music))
    source.shuffleAnswer = {
      ShuffleResult(
        listOf(song("s1", "One", 1), song("s2", "Two", 1), song("s3", "Three", 1)),
        discardedOutOfScope = 0,
      )
    }
    val vm = warm(source)
    advanceUntilIdle()
    vm.shuffle()
    advanceUntilIdle()

    vm.enqueueShuffled(1)
    advanceUntilIdle()

    assertThat(source.enqueueCalls).containsExactly(listOf("s2"))
    assertThat(source.playNextCalls).isEmpty()
    assertThat(source.playCalls).isEmpty()
  }

  @Test
  fun `playing a shuffled row next inserts that one track and starts nothing`() =
    runTest(dispatcher) {
      val source = FakeLibrarySource(listOf(music))
      source.shuffleAnswer = {
        ShuffleResult(listOf(song("s1", "One", 1), song("s2", "Two", 1)), discardedOutOfScope = 0)
      }
      val vm = warm(source)
      advanceUntilIdle()
      vm.shuffle()
      advanceUntilIdle()

      vm.playShuffledNext(0)
      advanceUntilIdle()

      assertThat(source.playNextCalls).containsExactly(listOf("s1"))
      assertThat(source.enqueueCalls).isEmpty()
      assertThat(source.playCalls).isEmpty()
    }

  @Test
  fun `queueing a shuffled row before the library has loaded touches nothing`() =
    runTest(dispatcher) {
      val source = FakeLibrarySource()
      val vm = warm(source)
      advanceUntilIdle()

      vm.enqueueShuffled(0)
      vm.playShuffledNext(0)
      advanceUntilIdle()

      assertThat(source.enqueueCalls).isEmpty()
      assertThat(source.playNextCalls).isEmpty()
    }

  @Test
  fun `queueing a shuffled row the list does not have touches nothing`() = runTest(dispatcher) {
    val source = FakeLibrarySource(listOf(music))
    source.shuffleAnswer = {
      ShuffleResult(listOf(song("s1", "One", 1)), discardedOutOfScope = 0)
    }
    val vm = warm(source)
    advanceUntilIdle()
    vm.shuffle()
    advanceUntilIdle()

    vm.enqueueShuffled(4)
    vm.playShuffledNext(-1)
    advanceUntilIdle()

    assertThat(source.enqueueCalls).isEmpty()
    assertThat(source.playNextCalls).isEmpty()
  }

  /** A tap that arrives while the screen is not `Content` -- see `playShuffled`'s own doc for how
   *  that happens -- must do nothing rather than launch an empty queue. */
  @Test
  fun `playing a shuffled row before the library has loaded touches nothing`() =
    runTest(dispatcher) {
      val source = FakeLibrarySource()
      val vm = warm(source)
      advanceUntilIdle()

      vm.playShuffled(0)
      advanceUntilIdle()

      assertThat(source.playCalls).isEmpty()
    }
}
