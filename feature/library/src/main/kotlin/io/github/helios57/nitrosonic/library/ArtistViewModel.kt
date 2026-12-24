package io.github.helios57.nitrosonic.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.helios57.nitrosonic.database.BrowseRepository
import io.github.helios57.nitrosonic.database.LibraryRepository
import io.github.helios57.nitrosonic.media.PlaybackLauncher
import io.github.helios57.nitrosonic.media.QueueEditor
import io.github.helios57.nitrosonic.model.Album
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.Song
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What the artist page needs. Every artist is one of a library: the same id can be in two. */
interface ArtistSource : QueueSink {
  suspend fun name(libraryId: Int, artistId: String): String?
  fun albums(libraryId: Int, artistId: String): Flow<List<Album>>
  fun appearsOn(libraryId: Int, artistId: String): Flow<List<Album>>
  suspend fun songs(libraryId: Int, artistId: String): List<Song>
  fun isBooks(libraryId: Int): Flow<Boolean>
  suspend fun coverArtUrl(coverArtId: String, sizePx: Int): String
  suspend fun play(songs: List<Song>, startIndex: Int)
}

@HiltViewModel
@OptIn(ExperimentalCoroutinesApi::class)
class ArtistViewModel(private val source: ArtistSource) : ViewModel() {

  @Inject
  constructor(
    browseRepository: BrowseRepository,
    libraryRepository: LibraryRepository,
    playbackLauncher: PlaybackLauncher,
    queueEditor: QueueEditor,
  ) : this(
    object : ArtistSource, QueueSink by QueueEditorSink(queueEditor) {
      override suspend fun name(libraryId: Int, artistId: String): String? =
        browseRepository.artistName(libraryId, artistId)
      override fun albums(libraryId: Int, artistId: String): Flow<List<Album>> =
        browseRepository.albumsByArtist(libraryId, artistId)
      override fun appearsOn(libraryId: Int, artistId: String): Flow<List<Album>> =
        browseRepository.albumsFeaturing(libraryId, artistId)
      override suspend fun songs(libraryId: Int, artistId: String): List<Song> =
        browseRepository.songsByArtist(libraryId, artistId)
      override fun isBooks(libraryId: Int): Flow<Boolean> = libraryRepository.libraries.map { all ->
        all.any { it.id == libraryId && it.role == LibraryRole.AUDIOBOOKS }
      }
      override suspend fun coverArtUrl(coverArtId: String, sizePx: Int): String =
        browseRepository.coverArtUrl(coverArtId, sizePx)
      override suspend fun play(songs: List<Song>, startIndex: Int) =
        playbackLauncher.play(songs, startIndex)
    },
  )

  private data class Opened(val libraryId: Int, val artistId: String)

  private val opened = MutableStateFlow<Opened?>(null)

  val uiState: StateFlow<ArtistUiState> =
    opened.flatMapLatest { artist ->
      if (artist == null) flowOf(ArtistUiState.Loading) else artist.content()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), ArtistUiState.Loading)

  private fun Opened.content(): Flow<ArtistUiState> = flow {
    // Not the artist before this one: this view model outlives its screen.
    emit(ArtistUiState.Loading)
    val name = source.name(libraryId, artistId)
    emitAll(
      combine(
        source.albums(libraryId, artistId),
        source.appearsOn(libraryId, artistId),
        source.isBooks(libraryId),
      ) { albums, appearsOn, isBooks ->
        artistContent(libraryId, artistId, name, albums, appearsOn, isBooks)
      },
    )
  }

  fun open(libraryId: Int, artistId: String) {
    opened.value = Opened(libraryId, artistId)
  }

  /** Everything of theirs, album after album as the page lists them. */
  fun play() = withSongs { source.play(it, 0) }

  fun shuffle() = withSongs { source.play(it.shuffled(), 0) }

  /** The two that leave what is playing alone. */
  fun playAllNext() = withSongs { source.playNext(it) }

  fun enqueueAll() = withSongs { source.enqueue(it) }

  /** Hands everything of theirs to [use]: to be put in a playlist. */
  fun withAllSongs(use: (List<Song>) -> Unit) = withSongs { use(it) }

  private fun withSongs(action: suspend (List<Song>) -> Unit) {
    val page = uiState.value as? ArtistUiState.Content ?: return
    viewModelScope.launch {
      val songs = page.inPageOrder(source.songs(page.libraryId, page.artistId))
      if (songs.isNotEmpty()) action(songs)
    }
  }

  suspend fun coverArtUrl(coverArtId: String, sizePx: Int): String =
    source.coverArtUrl(coverArtId, sizePx)

  private companion object {
    const val STOP_TIMEOUT_MILLIS = 5_000L
  }
}
