package io.github.helios57.muplay.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.helios57.muplay.database.BrowseRepository
import io.github.helios57.muplay.database.LibraryRepository
import io.github.helios57.muplay.database.LibrarySelection
import io.github.helios57.muplay.database.PlaylistRepository
import io.github.helios57.muplay.database.ShuffleRepository
import io.github.helios57.muplay.database.CredentialStore
import io.github.helios57.muplay.database.SyncEngine
import io.github.helios57.muplay.database.SyncFailure
import io.github.helios57.muplay.database.SyncProgress
import io.github.helios57.muplay.database.SyncState
import io.github.helios57.muplay.media.OfflineDownloads
import io.github.helios57.muplay.media.PlaybackLauncher
import io.github.helios57.muplay.media.QueueEditor
import io.github.helios57.muplay.model.Album
import io.github.helios57.muplay.model.Artist
import io.github.helios57.muplay.model.SearchResults
import io.github.helios57.muplay.model.ShuffleResult
import io.github.helios57.muplay.model.Song
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The library-and-browse operations [LibraryViewModel] needs, abstracted so a JVM test can fake
 * them with no Room database and no network client.
 *
 * [LibraryRepository], [BrowseRepository], [ShuffleRepository] and [SyncEngine] are all concrete,
 * `@Inject`-constructed classes backed by Room DAOs and a `SubsonicSourceProvider` -- they cannot
 * be subclassed into a hand-written fake, and constructing the real ones needs a device (Room) or
 * a live server. This project bans mock frameworks (`ConventionTest`), so this interface is the
 * only way [LibraryViewModel]'s own forwarding logic -- which library id reaches which call, in
 * which order, with which value -- can be proved on the JVM at all. Real usage is bound to the
 * four classes above by the `@Inject` secondary constructor below, the same shape
 * `:feature:setup`'s `SetupCredentialSink`/`SetupLibrarySink` split already established.
 */
interface LibrarySource : QueueSink, LibraryFilterSource {
  fun albums(libraryId: Int): Flow<List<Album>>
  suspend fun search(libraryId: Int, query: String, limit: Int): SearchResults
  suspend fun albumsByArtist(libraryId: Int, artistId: String): List<Album>
  suspend fun shuffle(libraryId: Int, size: Int): ShuffleResult
  suspend fun syncIfStale(): SyncState

  /** Brings the stored playlists up to date, so that their screen opens on what is current. */
  suspend fun refreshPlaylists()

  /**
   * How far the running sync has got, or [SyncProgress.Idle] between syncs.
   *
   * A flow beside [syncIfStale] rather than a value it returns, because the whole point of it is
   * to be read *while* that suspending call is still running.
   */
  val syncProgress: Flow<SyncProgress>

  /**
   * One emission each time an account signs in after this source was created. This screen's view
   * model lives as long as the activity, so it outlives a sign-out and needs telling that the
   * library it synced at start-up now belongs to somebody else. Empty by default.
   */
  val signIns: Flow<Unit> get() = kotlinx.coroutines.flow.emptyFlow()

  suspend fun coverArtUrl(coverArtId: String, sizePx: Int): String
  suspend fun allIds(): List<Int>

  /**
   * Starts playback. On the seam for the same reason every other member is: [PlaybackLauncher]
   * builds a `MediaController` handshake, which needs a bound media session and therefore a device.
   * The arguments are the whole contract -- **which** songs, from **which** index -- and a JVM test
   * can hold both to a value here.
   */
  suspend fun play(songs: List<Song>, startIndex: Int)
}

/**
 * Wiring only. Every rule about what the screen shows lives in [libraryContent], which is pure
 * and unit-tested; this class combines flows, runs the three actions, and holds the selection.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LibraryViewModel(
  private val source: LibrarySource,
) : ViewModel() {

  @Inject
  constructor(
    libraryRepository: LibraryRepository,
    browseRepository: BrowseRepository,
    shuffleRepository: ShuffleRepository,
    syncEngine: SyncEngine,
    credentialStore: CredentialStore,
    playbackLauncher: PlaybackLauncher,
    librarySelection: LibrarySelection,
    queueEditor: QueueEditor,
    playlistRepository: PlaylistRepository,
    offlineDownloads: OfflineDownloads,
  ) : this(
    object :
      LibrarySource,
      QueueSink by QueueEditorSink(queueEditor),
      // The chip row this screen has always drawn, now shared with the folders and playlists tabs
      // -- see `LibraryFilterSource`. Delegated rather than overridden here so that all three
      // seams reach `LibrarySelection` through one implementation.
      LibraryFilterSource by LibrarySelectionFilter(libraryRepository, librarySelection) {
      override fun albums(libraryId: Int): Flow<List<Album>> = browseRepository.albums(libraryId)
      override suspend fun search(libraryId: Int, query: String, limit: Int): SearchResults =
        browseRepository.search(libraryId, query, limit)
      override suspend fun albumsByArtist(libraryId: Int, artistId: String): List<Album> =
        browseRepository.albumsByArtist(libraryId, artistId).first()
      override suspend fun shuffle(libraryId: Int, size: Int): ShuffleResult =
        shuffleRepository.shuffle(libraryId, size)
      override suspend fun syncIfStale(): SyncState = syncEngine.syncIfStale()
      override suspend fun refreshPlaylists() {
        playlistRepository.refresh()
        // One that is kept on this phone may have changed.
        offlineDownloads.resume()
      }
      override val syncProgress: Flow<SyncProgress> = syncEngine.progress
      // Every identity after the first one this source sees: the first is the account `init`
      // already syncs for. A sign-out's null is skipped -- there is nothing to sync then.
      override val signIns: Flow<Unit> = credentialStore.credentials
        .map { it?.let { stored -> stored.baseUrl to stored.username } }
        .distinctUntilChanged()
        .drop(1)
        .filterNotNull()
        .map { }
      override suspend fun coverArtUrl(coverArtId: String, sizePx: Int): String =
        browseRepository.coverArtUrl(coverArtId, sizePx)
      override suspend fun allIds(): List<Int> = libraryRepository.allIds()
      override suspend fun play(songs: List<Song>, startIndex: Int) =
        playbackLauncher.play(songs, startIndex)
    },
  )

  private val query = MutableStateFlow("")
  private val shuffleResult = MutableStateFlow<ShuffleResult?>(null)
  private val notice = MutableStateFlow<LibraryNotice>(LibraryNotice.Idle)

  /** The search the screen is showing, or null while it shows the library. See [search]. */
  private val answer = MutableStateFlow<SearchAnswer?>(null)
  private var searching: Job? = null

  /**
   * [notice] with a running sync's progress kept current from the engine.
   *
   * [refresh] can only state that a sync has *started*; how far it has got arrives afterwards, on
   * its own flow, while `syncIfStale` is still suspended. Folding the two here rather than
   * combining them into `uiState` separately keeps `libraryContent`'s signature -- and every
   * caller of it -- unchanged, and means there is no state in which the screen could show "syncing"
   * and a progress figure taken from two different moments.
   */
  private val syncingNotice: Flow<LibraryNotice> =
    combine(notice, source.syncProgress) { current, progress ->
      // `Idle` means *no sync is running*, which contradicts a notice that says one is -- and the
      // notice is the half that knows, because [refresh] sets it before the engine has been
      // reached at all. So the engine's value is taken only when it has something to say. Without
      // this the first-run screen spends the gap between "a sync started" and the engine's first
      // emission reporting `Syncing(Idle)`, a state that means two opposite things at once.
      if (current is LibraryNotice.Syncing && progress != SyncProgress.Idle) {
        LibraryNotice.Syncing(progress)
      } else {
        current
      }
    }

  private val albums: Flow<List<Album>> =
    combine(source.libraries, source.selectedLibraryId) { libraries, selected ->
      libraries.firstOrNull { it.id == selected }?.id ?: libraries.firstOrNull()?.id
    }.flatMapLatest { id ->
      if (id == null) flowOf(emptyList()) else source.albums(id)
    }

  val uiState: StateFlow<LibraryUiState> =
    combine(
      source.libraries,
      source.selectedLibraryId,
      query,
      albums,
      combine(answer, shuffleResult, syncingNotice, ::Triple),
    ) { libraries, selected, currentQuery, currentAlbums, extras ->
      libraryContent(
        libraries = libraries,
        selectedLibraryId = selected,
        query = currentQuery,
        albums = currentAlbums,
        search = extras.first,
        shuffle = extras.second,
        notice = extras.third,
      )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), LibraryUiState.Loading)

  /** The library [answer] and [shuffleResult] are from, or null before one is known. */
  private var shownLibrary: Int? = null

  init {
    refresh()
    // The selection is shared with the folders and the playlists, so it also changes while this
    // screen is away, and what was found here is then from the library before.
    source.selectedLibraryId.onEach { id ->
      when (shownLibrary) {
        id -> Unit
        // The first one to be known. What was typed until now has had nothing to look in.
        null -> {
          shownLibrary = id
          search(query.value)
        }
        else -> show(id)
      }
    }.launchIn(viewModelScope)
    source.signIns.onEach {
      // What was typed, found and drawn for the account before is not this one's.
      shuffleResult.value = null
      search("")
      refresh()
    }.launchIn(viewModelScope)
  }

  fun selectLibrary(id: Int) {
    source.selectLibrary(id)
    show(id)
  }

  /**
   * Starts [id]'s library afresh. A shuffle belongs to the library it was drawn from; carrying it
   * across a switch would show music tracks under the audiobook tab, which is precisely the
   * confusion this app removes.
   */
  private fun show(id: Int?) {
    shownLibrary = id
    shuffleResult.value = null
    search("")
  }

  /**
   * Searches for what is now in the search box, once the typing pauses.
   *
   * **The search before this one is cancelled**, so the answer on the screen is always to the
   * newest query that has one: left running, the slow query for "a" could finish after the quick
   * one for "abba" and replace its results. The text itself is on the screen at once either way.
   */
  fun search(newQuery: String) {
    query.value = newQuery
    searching?.cancel()
    if (newQuery.isBlank()) {
      answer.value = null
      return
    }
    searching = viewModelScope.launch {
      delay(SEARCH_DEBOUNCE_MILLIS)
      val id = currentLibraryId() ?: return@launch
      answer.value = SearchAnswer(newQuery, source.search(id, newQuery, SEARCH_LIMIT), artist = null)
    }
  }

  /** Shows a found artist's albums in place of the results they were found in. */
  fun openArtist(artist: Artist) {
    val from = answer.value ?: return
    viewModelScope.launch {
      val albums = source.albumsByArtist(artist.libraryId, artist.id)
      // Only over the results the artist was tapped in: a newer answer is what is wanted by now.
      answer.compareAndSet(from, from.copy(artist = ArtistAlbums(artist, albums)))
    }
  }

  /** Back to the results the artist was found in. */
  fun closeArtist() {
    answer.update { it?.copy(artist = null) }
  }

  /**
   * Draws a shuffle, and **says so when it fails**.
   *
   * The failure used to be swallowed into `ShuffleResult(emptyList(), 0)`, which the screen
   * renders identically to a shuffle nobody has tapped: server asleep, tap Shuffle, nothing
   * happens, no explanation anywhere. A `runCatching` whose `getOrElse` discards the exception is
   * the shape to distrust — it converts a failure into a legitimate-looking empty success.
   */
  fun shuffle() {
    viewModelScope.launch {
      val id = currentLibraryId() ?: return@launch
      runCatching { source.shuffle(id, ShuffleRepository.DEFAULT_SHUFFLE_SIZE) }
        .onSuccess { result ->
          shuffleResult.value = result
          // Clear only our own stale failure. A sync notice belongs to the sync and outlives this.
          if (notice.value is LibraryNotice.ShuffleFailed) notice.value = LibraryNotice.Idle
        }
        .onFailure { notice.value = LibraryNotice.ShuffleFailed(SyncFailure.of(it)) }
    }
  }

  /**
   * Reconciles the mirror if the server has rescanned since the last committed sync.
   *
   * **This is the only thing in the app that syncs, and it only runs when something calls it** --
   * once from [init], and once per tap of the screen's Refresh action. There is deliberately no
   * periodic poller: spec §4's *"poll"* is about `getScanStatus`'s watermark being the delta
   * primitive, not about a background service, and a timer that wakes to ask a question nobody is
   * waiting for is battery spent on a user who is not looking at the screen. The user asks; the
   * app answers.
   *
   * Every message below is true when it is shown. [SyncState.ScanInProgress] used to read *"your
   * library will update shortly"*, which was a promise no code kept -- nothing re-checked, ever. It
   * now describes the situation and names the control that resolves it.
   */
  fun refresh() {
    viewModelScope.launch {
      // `Preparing`, not a guess: nothing countable exists until the engine has answered, and
      // `syncingNotice` replaces this the moment it does.
      notice.value = LibraryNotice.Syncing(SyncProgress.Preparing)
      val state = source.syncIfStale()
      notice.value = when (state) {
        SyncState.UpToDate -> LibraryNotice.Idle
        // A library the server would not let this account read was skipped and the rest synced.
        // Said, because otherwise that library's chip simply stays empty with no reason given.
        is SyncState.Synced ->
          if (state.refused.isEmpty()) LibraryNotice.Idle
          else LibraryNotice.Failed(SyncFailure.NotFound(state.refused.values.first()))
        SyncState.ScanInProgress -> LibraryNotice.ScanInProgress
        // Typed, not flattened: `SyncFailure.of` is what stops a changed password, a 502, a lapsed
        // certificate and a blocked cleartext request all reading as "could not reach the server".
        is SyncState.Failed -> LibraryNotice.Failed(SyncFailure.of(state.cause))
      }
      // Asked again, because the answer on the screen is from before. The first sync is when it
      // matters: a search during it finds nothing and went on saying so afterwards. An artist that
      // was opened from the answer stays open.
      if (state is SyncState.Synced && answer.value?.artist == null) search(query.value)
      // After the notice, so nobody waits for it, and its failure is not reported: this screen did
      // not promise playlists, and theirs asks again and says what went wrong. Also when the
      // library was up to date -- editing a playlist is not a scan and moves nothing the sync reads.
      if (state !is SyncState.Failed) runCatching { source.refreshPlaylists() }
    }
  }

  /**
   * Plays the shuffle result, from the row the user tapped.
   *
   * The songs come from `ShuffleRepository`, which has already dropped anything the mirror does not
   * agree belongs to the selected library -- see Plan 2 Task 7. This method adds no scope check of
   * its own, deliberately: a second, weaker copy of that guard here would be a place for the two to
   * disagree, and the one that is wrong would be the one nobody tested.
   *
   * The early return is not defensive padding: `uiState` is `Loading` until the mirror has been
   * read, and a shuffle row cannot be tapped then -- but `stateIn(WhileSubscribed)` also drops back
   * to its initial value once the screen has been gone for five seconds, so a stale tap really can
   * arrive here in a non-`Content` state.
   */
  fun playShuffled(startIndex: Int) {
    val content = uiState.value as? LibraryUiState.Content ?: return
    viewModelScope.launch { source.play(content.shuffled, startIndex) }
  }

  /**
   * Adds the tapped shuffle row to the end of the queue, and **changes nothing about what is
   * playing** -- the same promise every other queue control in this app makes.
   *
   * One song and not the shuffle: the shuffle *result* is what [playShuffled] launches, and a row's
   * queue button that quietly queued forty tracks would be the same control saying two things.
   *
   * The guards are [playShuffled]'s and they earn their own tests: a tap arriving in a non-`Content`
   * state (see that method's doc for how) and a row a newer shuffle no longer has are two different
   * paths through this one line.
   */
  fun enqueueShuffled(index: Int) {
    shuffledAt(index)?.let { song -> viewModelScope.launch { source.enqueue(listOf(song)) } }
  }

  /** Inserts the tapped shuffle row directly after whatever is playing. See [enqueueShuffled]. */
  fun playShuffledNext(index: Int) {
    shuffledAt(index)?.let { song -> viewModelScope.launch { source.playNext(listOf(song)) } }
  }

  /**
   * Plays the songs a search found, from the one that was tapped. See [playShuffled]; a chapter of
   * a book is not played this way, see [bookOfFoundSong].
   */
  fun playFound(startIndex: Int) {
    val songs = foundSongs()
    if (startIndex in songs.indices) viewModelScope.launch { source.play(songs, startIndex) }
  }

  /** Adds the tapped found song to the end of the queue. See [enqueueShuffled]. */
  fun enqueueFound(index: Int) {
    foundSongs().getOrNull(index)?.let { song -> viewModelScope.launch { source.enqueue(listOf(song)) } }
  }

  /** Inserts the tapped found song directly after whatever is playing. See [enqueueShuffled]. */
  fun playFoundNext(index: Int) {
    foundSongs().getOrNull(index)?.let { song -> viewModelScope.launch { source.playNext(listOf(song)) } }
  }

  private fun foundSongs(): List<Song> {
    val found = (uiState.value as? LibraryUiState.Content)?.found
    return if (found == null) emptyList() else found.songs
  }

  /** `orEmpty` and not a second `?.`: `Content.shuffled` is non-null, so `?.shuffled?.getOrNull(..)`
   *  emits a null check no input can take -- the branch that reddened three floors in this module. */
  private fun shuffledAt(index: Int): Song? =
    (uiState.value as? LibraryUiState.Content)?.shuffled.orEmpty().getOrNull(index)

  private suspend fun currentLibraryId(): Int? =
    (uiState.value as? LibraryUiState.Content)?.selectedLibraryId
      ?: source.allIds().firstOrNull()

  suspend fun coverArtUrl(coverArtId: String, sizePx: Int): String =
    source.coverArtUrl(coverArtId, sizePx)

  private companion object {
    const val STOP_TIMEOUT_MILLIS = 5_000L
    const val SEARCH_LIMIT = 50

    /** Shorter than a pause for thought, longer than the gap between two keys of one word. */
    const val SEARCH_DEBOUNCE_MILLIS = 150L
  }
}
