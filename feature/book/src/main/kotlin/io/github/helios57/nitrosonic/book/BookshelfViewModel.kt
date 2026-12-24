package io.github.helios57.nitrosonic.book

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.helios57.nitrosonic.database.AudiobookRepository
import io.github.helios57.nitrosonic.database.BrowseRepository
import io.github.helios57.nitrosonic.database.ListeningSettings
import io.github.helios57.nitrosonic.model.BookSummary
import io.github.helios57.nitrosonic.model.ShelfSort
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * What the shelf needs, abstracted for the reason every other view model in this codebase
 * abstracts its repositories: [AudiobookRepository] and [BrowseRepository] are concrete,
 * `@Inject`-constructed classes over Room, and [BookPlaybackLauncher] needs a bound
 * `MediaSession`. None of the three can be subclassed into a hand-written fake, this project bans
 * mock frameworks, so a seam is the only way this class's own decisions are provable anywhere but
 * on an emulator. Same shape and same reason as `:feature:library`'s `LibrarySource` and
 * `:feature:player`'s `PlaybackControls`.
 *
 * **Primitives, not intentions.** [resume] is the launcher's `resume` and nothing more; the
 * "play it and open the player" pair that the screen performs is composed at the call site, where
 * a test can see the order.
 */
interface BookshelfSource {

  fun bookshelf(): Flow<List<BookSummary>>

  /** The stored speed of each book that has one, by book id. */
  fun speeds(): Flow<Map<String, Float>>

  fun sort(): Flow<ShelfSort>

  suspend fun setSort(sort: ShelfSort)

  suspend fun resume(bookId: String)

  /** Suspending because building an authenticated cover URL reads the stored credentials. */
  suspend fun coverArtUrl(coverArtId: String, sizePx: Int): String
}

/**
 * The shelf.
 *
 * Every rule about *what it shows* lives in [bookshelfUiState], which is pure and gated on the
 * fast tier. This class combines four flows, holds the filter and forwards the actions.
 *
 * [stateDispatcher] is where that function runs. A position is written every five seconds, and
 * sorting a few hundred books for it does not belong on the thread that draws them.
 */
@HiltViewModel
class BookshelfViewModel(
  private val source: BookshelfSource,
  stateDispatcher: CoroutineDispatcher,
) : ViewModel() {

  @Inject
  constructor(
    audiobookRepository: AudiobookRepository,
    browseRepository: BrowseRepository,
    launcher: BookPlaybackLauncher,
    listeningSettings: ListeningSettings,
  ) : this(
    object : BookshelfSource {
      override fun bookshelf(): Flow<List<BookSummary>> = audiobookRepository.bookshelf()

      override fun speeds(): Flow<Map<String, Float>> = audiobookRepository.observeSpeeds()

      override fun sort(): Flow<ShelfSort> = listeningSettings.shelfSort

      override suspend fun setSort(sort: ShelfSort) = listeningSettings.setShelfSort(sort)

      override suspend fun resume(bookId: String) = launcher.resume(bookId)

      override suspend fun coverArtUrl(coverArtId: String, sizePx: Int): String =
        browseRepository.coverArtUrl(coverArtId, sizePx)
    },
    Dispatchers.Default,
  )

  /** Not stored: a filter forgotten overnight hides books, and nobody goes looking for why. */
  private val filter = MutableStateFlow(ShelfFilter.ALL)

  /**
   * `initialValue` comes from [bookshelfUiState] rather than being the literal
   * [BookshelfUiState.Loading], and that is not a flourish. "The first query has not returned" is a
   * decision that function already owns and is already gated for; writing the constant here would be
   * a second place that answers it, and the day somebody decides an un-returned shelf should render
   * something else, one of the two would be missed.
   */
  val uiState: StateFlow<BookshelfUiState> =
    combine(source.bookshelf(), source.speeds(), source.sort(), filter, ::bookshelfUiState)
      .flowOn(stateDispatcher)
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = bookshelfUiState(null, emptyMap(), ShelfSort.RECENT, ShelfFilter.ALL),
      )

  fun setSort(sort: ShelfSort) {
    viewModelScope.launch { source.setSort(sort) }
  }

  fun setFilter(chosen: ShelfFilter) {
    filter.value = chosen
  }

  fun resume(bookId: String) {
    viewModelScope.launch { source.resume(bookId) }
  }

  suspend fun coverArtUrl(coverArtId: String, sizePx: Int): String =
    source.coverArtUrl(coverArtId, sizePx)

  private companion object {
    const val STOP_TIMEOUT_MILLIS = 5_000L
  }
}
