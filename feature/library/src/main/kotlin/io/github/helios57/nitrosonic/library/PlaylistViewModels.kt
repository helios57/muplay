package io.github.helios57.nitrosonic.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.helios57.nitrosonic.database.CredentialStore
import io.github.helios57.nitrosonic.database.LibraryRepository
import io.github.helios57.nitrosonic.database.LibrarySelection
import io.github.helios57.nitrosonic.database.PlaylistRepository
import io.github.helios57.nitrosonic.database.OfflinePlaylist
import io.github.helios57.nitrosonic.database.StoredPlaylists
import io.github.helios57.nitrosonic.database.SyncFailure
import io.github.helios57.nitrosonic.media.DownloadActivity
import io.github.helios57.nitrosonic.media.OfflineDownloads
import io.github.helios57.nitrosonic.media.PlaybackLauncher
import io.github.helios57.nitrosonic.media.QueueEditor
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.PlaylistWithSongs
import io.github.helios57.nitrosonic.model.Song
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What the two playlist screens need.
 *
 * Both are on one seam because they read the same store and fail the same way; splitting them would
 * be two interfaces with one implementation each and the same fake written twice.
 */
interface PlaylistSource : QueueSink, LibraryFilterSource {

  /** The playlists stored on this phone, now and whenever that changes. */
  fun stored(): Flow<StoredPlaylists>

  /** One stored playlist with its songs, or null while there is none. */
  fun stored(playlistId: String, fallbackLibraryId: Int): Flow<PlaylistWithSongs?>

  /** Brings the stored playlists up to date, and says how many the server listed. */
  suspend fun refresh(): Int

  /** Brings one stored playlist up to date. */
  suspend fun refresh(playlistId: String)

  suspend fun play(songs: List<Song>, startIndex: Int)

  /** Playlists kept on this phone, and how much of each has arrived. */
  fun kept(): Flow<List<OfflinePlaylist>>

  val downloads: Flow<DownloadActivity>

  suspend fun keep(playlist: Playlist, songs: List<Song>)

  suspend fun forget(playlistId: String)

  /** The kept copy of [playlistId], downloaded songs only -- what can play with no connection. */
  suspend fun keptCopy(playlistId: String): PlaylistWithSongs?

  fun resumeDownloads()

  /** Who is signed in. */
  suspend fun username(): String?
}

/**
 * Wiring for the playlist list: the stored playlists, refreshed behind the reader's back.
 *
 * **`Failed` is a first-class state here.** A server that cannot be reached is ordinary operation
 * rather than an exception -- and a `runCatching { }.getOrDefault(emptyList())` would render that as
 * "you have no playlists", which is a different and untrue statement. That exact collapse was a live
 * defect in `LibraryViewModel.shuffle`; this is the same shape, so it gets the same treatment.
 */
@HiltViewModel
class PlaylistsViewModel(
  private val source: PlaylistSource,
) : ViewModel() {

  @Inject
  constructor(
    playlistRepository: PlaylistRepository,
    libraryRepository: LibraryRepository,
    librarySelection: LibrarySelection,
    playbackLauncher: PlaybackLauncher,
    queueEditor: QueueEditor,
    offlineDownloads: OfflineDownloads,
    credentialStore: CredentialStore,
  ) : this(
    PlaylistRepositorySource(
      playlistRepository,
      libraryRepository,
      librarySelection,
      playbackLauncher,
      queueEditor,
      offlineDownloads,
      credentialStore,
    ),
  )

  /**
   * How the last refresh went. It keeps saying so while the next one runs, so a refresh that finds
   * nothing new changes nothing on the screen, and one that fails again does not blink.
   */
  private val refreshed = MutableStateFlow<PlaylistsRefresh>(PlaylistsRefresh.Running)
  private var refreshing: Job? = null

  val uiState: StateFlow<PlaylistsUiState> =
    combine(
      source.stored(),
      refreshed,
      // Switching library re-folds what is stored; it asks the server nothing.
      combine(source.libraries, source.selectedLibraryId, ::LibraryFilterState),
      source.kept(),
      ::playlistsContent,
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), PlaylistsUiState.Loading)

  init {
    refresh()
    // A download stopped by a lost connection, or by the process ending, picks up here.
    source.resumeDownloads()
  }

  /** Switches library, for every browse screen at once -- see `LibrarySelection`. */
  fun selectLibrary(id: Int) = source.selectLibrary(id)

  private var shown = false

  /**
   * The screen came (back) into view. This view model outlives the screen, and the playlists may
   * have been edited in another client meanwhile, or belong to another server by now. The first
   * showing is covered by `init`; every later one asks again, behind the list that is on screen.
   */
  fun onShown() {
    if (shown) refresh()
    shown = true
  }

  /** Asks the server what has changed. One still running is dropped: this one asks the same. */
  fun refresh() {
    refreshing?.cancel()
    refreshed.update { if (it is PlaylistsRefresh.Failed) it.copy(retrying = true) else it }
    refreshing = viewModelScope.launch {
      refreshed.value = attempt { source.refresh() }.fold(
        onSuccess = { PlaylistsRefresh.Done(listed = it) },
        onFailure = { PlaylistsRefresh.Failed(SyncFailure.of(it)) },
      )
    }
  }

  private companion object {
    const val STOP_TIMEOUT_MILLIS = 5_000L
  }
}

/**
 * [block]'s result or what it threw. Not `runCatching`, which would also catch being cancelled --
 * and a refresh dropped for a newer one would then report itself as failed.
 */
internal suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
  Result.success(block())
} catch (e: CancellationException) {
  throw e
} catch (e: Exception) {
  Result.failure(e)
}

/** Wiring for one playlist's songs: the stored copy at once, and what the server says after that. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PlaylistViewModel(
  private val source: PlaylistSource,
) : ViewModel() {

  @Inject
  constructor(
    playlistRepository: PlaylistRepository,
    libraryRepository: LibraryRepository,
    librarySelection: LibrarySelection,
    playbackLauncher: PlaybackLauncher,
    queueEditor: QueueEditor,
    offlineDownloads: OfflineDownloads,
    credentialStore: CredentialStore,
  ) : this(
    PlaylistRepositorySource(
      playlistRepository,
      libraryRepository,
      librarySelection,
      playbackLauncher,
      queueEditor,
      offlineDownloads,
      credentialStore,
    ),
  )

  /** The playlist this screen is on, with its own [refreshed] so that a late answer about the one
   *  before it has nowhere to go. */
  private class Opened(val playlistId: String) {
    val refreshed = MutableStateFlow<PlaylistRefresh>(PlaylistRefresh.Running)
    var refreshing: Job? = null
  }

  private val opened = MutableStateFlow<Opened?>(null)

  private val state: StateFlow<PlaylistUiState> =
    opened.flatMapLatest { opened ->
      if (opened == null) flowOf(PlaylistUiState.Loading) else playlist(opened)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, PlaylistUiState.Loading)

  val uiState: StateFlow<PlaylistUiState> =
    combine(state, source.kept(), source.downloads) { current, kept, activity ->
      if (current !is PlaylistUiState.Content) return@combine current
      current.copy(offline = offlineStatus(kept.firstOrNull { it.playlist.id == current.playlist.id }, activity))
    }.stateIn(viewModelScope, SharingStarted.Eagerly, PlaylistUiState.Loading)

  private fun playlist(opened: Opened): Flow<PlaylistUiState> = flow {
    // Not the playlist before this one, for as long as it takes to read this one.
    emit(PlaylistUiState.Loading)
    val library = source.selectedLibraryId.first() ?: NO_LIBRARY
    val username = source.username()
    emitAll(
      combine(source.stored(opened.playlistId, library), opened.refreshed) { stored, refreshed ->
        playlistContent(stored, refreshed, username)
      },
    )
  }

  /**
   * Called from the screen's `LaunchedEffect(playlistId)`, the way `AlbumViewModel.load` is -- so
   * also on every return to the screen and every rotation. Each of those asks the server again and
   * none of them takes away what is shown while it does.
   */
  fun open(playlistId: String) {
    if (opened.value?.playlistId != playlistId) opened.value = Opened(playlistId)
    retry()
  }

  /** Asks the server again for the playlist on screen, keeping what is shown until it answers. */
  fun retry() {
    val opened = opened.value ?: return
    opened.refreshing?.cancel()
    opened.refreshed.update { if (it is PlaylistRefresh.Failed) it.copy(retrying = true) else it }
    opened.refreshing = viewModelScope.launch {
      opened.refreshed.value = attempt { source.refresh(opened.playlistId) }.fold(
        onSuccess = { PlaylistRefresh.Done },
        onFailure = {
          val failure = SyncFailure.of(it)
          val kept = if (failure.isUnreachable()) source.keptCopy(opened.playlistId) else null
          PlaylistRefresh.Failed(failure, kept)
        },
      )
    }
  }

  fun play(startIndex: Int) {
    // `orEmpty` rather than a second `?: return`: a not-yet-loaded playlist and an out-of-range
    // index are the same behaviour, so a null guard beside the range check is a branch no test can
    // tell apart from it. Same reasoning as `FolderViewModel.playTrack`.
    val songs = (state.value as? PlaylistUiState.Content)?.songs.orEmpty()
    if (startIndex !in songs.indices) return
    viewModelScope.launch { source.play(songs, startIndex) }
  }

  fun shuffle() {
    val songs = (state.value as? PlaylistUiState.Content)?.songs.orEmpty()
    if (songs.isEmpty()) return
    viewModelScope.launch { source.play(songs.shuffled(), 0) }
  }

  /**
   * Adds the tapped row to the end of the queue, and **changes nothing about what is playing** --
   * the distinction the control exists for. [playNext] is its sibling.
   */
  fun enqueue(index: Int) {
    songAt(index)?.let { song -> viewModelScope.launch { source.enqueue(listOf(song)) } }
  }

  /** Inserts the tapped row directly after whatever is playing. See [enqueue]. */
  fun playNext(index: Int) {
    songAt(index)?.let { song -> viewModelScope.launch { source.playNext(listOf(song)) } }
  }

  /**
   * Puts the **whole playlist** on the end of the queue, in the playlist's own order.
   *
   * Not `play(0)` and not `shuffle()`: the promise every queue control in this app makes is that it
   * leaves what is playing alone, and the two methods above it are exactly the ones an
   * implementation would reach for by mistake. The order is the playlist's, because a playlist is
   * an order -- that is what distinguishes it from the album it was assembled from.
   */
  fun enqueueAll() {
    songsOnScreen()?.let { songs -> viewModelScope.launch { source.enqueue(songs) } }
  }

  /** Inserts the whole playlist directly after whatever is playing. See [enqueueAll]. */
  fun playAllNext() {
    songsOnScreen()?.let { songs -> viewModelScope.launch { source.playNext(songs) } }
  }

  /** Downloads this playlist as it is on screen now. Not offered on the kept copy itself. */
  fun keepOffline() {
    val content = state.value as? PlaylistUiState.Content ?: return
    if (content.fromKept) return
    viewModelScope.launch { source.keep(content.playlist, content.songs) }
  }

  fun removeOffline() {
    val content = state.value as? PlaylistUiState.Content ?: return
    viewModelScope.launch { source.forget(content.playlist.id) }
  }

  fun retryDownloads() = source.resumeDownloads()

  private fun songsOnScreen(): List<Song>? = (state.value as? PlaylistUiState.Content)?.songs

  /** `orEmpty` rather than a second `?.`, for the reason [play] states: `Content.songs` is
   *  non-null, so a null check on it is a branch nothing can take. Measured at 29/32 before. */
  private fun songAt(index: Int): Song? =
    (state.value as? PlaylistUiState.Content)?.songs.orEmpty().getOrNull(index)

  private companion object {
    /** Stamped on a song the mirror does not know, when no library has been chosen either. */
    const val NO_LIBRARY = 0
  }
}

/**
 * The one real implementation of [PlaylistSource], shared by both view models.
 *
 * A named class rather than two `object :` expressions, so the two screens cannot drift into
 * reading the same playlist through two slightly different calls.
 */
private class PlaylistRepositorySource(
  private val playlistRepository: PlaylistRepository,
  libraryRepository: LibraryRepository,
  librarySelection: LibrarySelection,
  private val playbackLauncher: PlaybackLauncher,
  queueEditor: QueueEditor,
  private val offlineDownloads: OfflineDownloads,
  private val credentialStore: CredentialStore,
) : PlaylistSource,
  QueueSink by QueueEditorSink(queueEditor),
  LibraryFilterSource by LibrarySelectionFilter(libraryRepository, librarySelection) {
  override fun stored(): Flow<StoredPlaylists> = playlistRepository.observe()
  override fun stored(playlistId: String, fallbackLibraryId: Int): Flow<PlaylistWithSongs?> =
    playlistRepository.observe(playlistId, fallbackLibraryId)

  // The downloader after each refresh: a playlist that is kept on this phone may have changed.
  override suspend fun refresh(): Int =
    playlistRepository.refresh().also { offlineDownloads.resume() }

  override suspend fun refresh(playlistId: String) {
    playlistRepository.refresh(playlistId)
    offlineDownloads.resume()
  }

  override suspend fun play(songs: List<Song>, startIndex: Int) =
    playbackLauncher.play(songs, startIndex)

  override fun kept(): Flow<List<OfflinePlaylist>> = offlineDownloads.saved()

  override val downloads: Flow<DownloadActivity> = offlineDownloads.state

  override suspend fun keep(playlist: Playlist, songs: List<Song>) = offlineDownloads.save(playlist, songs)

  override suspend fun forget(playlistId: String) = offlineDownloads.remove(playlistId)

  override suspend fun keptCopy(playlistId: String): PlaylistWithSongs? =
    offlineDownloads.keptCopy(playlistId)

  override fun resumeDownloads() = offlineDownloads.resume()

  override suspend fun username(): String? = credentialStore.load()?.username
}
