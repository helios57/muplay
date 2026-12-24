package io.github.helios57.nitrosonic.book

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.helios57.nitrosonic.database.AudiobookRepository
import io.github.helios57.nitrosonic.database.BookmarkRepository
import io.github.helios57.nitrosonic.database.BookmarkStore
import io.github.helios57.nitrosonic.database.BrowseRepository
import io.github.helios57.nitrosonic.database.ListeningSettings
import io.github.helios57.nitrosonic.media.AudiobookSnapshot
import io.github.helios57.nitrosonic.media.BookChapter
import io.github.helios57.nitrosonic.media.BookTimeline
import io.github.helios57.nitrosonic.media.PlaybackConnection
import io.github.helios57.nitrosonic.media.PlaybackState
import io.github.helios57.nitrosonic.media.isPlayingOrLoading
import io.github.helios57.nitrosonic.media.SleepTimerController
import io.github.helios57.nitrosonic.model.BookSettings
import io.github.helios57.nitrosonic.model.BookSummary
import io.github.helios57.nitrosonic.model.Bookmark
import io.github.helios57.nitrosonic.model.SkipLengths
import io.github.helios57.nitrosonic.model.SleepTimerRequest
import io.github.helios57.nitrosonic.model.SleepTimerState
import io.github.helios57.nitrosonic.model.StopMark
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Everything the book player touches. A seam, for the reason [BookshelfSource] documents, and the
 * widest one in this module because a book player is the screen that talks to the most machinery.
 *
 * **Primitives, not intentions**, throughout, and the two that matter most are [isPlaying] and
 * [currentPositionMs]. Both read the **player** rather than the last published [playback]
 * snapshot: `PlaybackConnection` samples on a 250 ms ticker, and a nudge or a play/pause computed
 * from a stale snapshot moves the wrong way. That is the same defect `PlaybackControls` was shaped
 * to prevent in `:feature:player`, and it is worse here -- a listener taps +30 s repeatedly.
 */
interface BookPlayerControls {

  val playback: StateFlow<PlaybackState>

  /** The current item alone. Watching [playback] keeps the position being read; this does not. */
  val mediaId: Flow<String?>

  val sleepTimer: StateFlow<SleepTimerState>

  val skipLengths: Flow<SkipLengths>

  val bookmarks: BookmarkStore

  /** Connects to the session. Without it [playback] never emits and the screen stays blank. */
  suspend fun connect()

  suspend fun isPlaying(): Boolean

  suspend fun play()

  suspend fun pause()

  /**
   * Re-prepares the player after a failure, and starts it again.
   *
   * The same member `:feature:player`'s `PlaybackControls` grows, and for the same reason: a player
   * Media3 has moved to `STATE_IDLE` ignores [play] entirely. It is declared here rather than
   * shared because these two feature modules do not depend on each other -- see [BookPlayerControls]
   * and `PlaybackControls` on why each screen owns its own seam.
   */
  suspend fun retry()

  /** What the player has loaded right now, not what was last sampled. */
  suspend fun currentMediaId(): String?

  /** The position **inside the current item**, which is what `BookTimeline` compares against. */
  suspend fun currentPositionMs(): Long

  /**
   * A place in the book: which file, and how far into it. The only seek there is. One without a
   * file seeked in whatever was loaded, and one with a queue index in whatever was queued there.
   */
  suspend fun seekTo(mediaId: String, positionMs: Long)

  suspend fun setSpeed(speed: Float)

  suspend fun setSkipSilence(bookId: String, enabled: Boolean)

  fun startSleepTimer(request: SleepTimerRequest)

  fun cancelSleepTimer()

  fun extendSleepTimer()

  suspend fun setSkipLengths(lengths: SkipLengths)

  /** Which book a playing media id belongs to, or `null` if it is not an audiobook at all. */
  suspend fun bookIdFor(mediaId: String): String?

  suspend fun book(bookId: String): BookSummary?

  suspend fun timeline(bookId: String): List<BookChapter>

  /** What is known of [timeline] without a request: see `BookTimelineReader.fileChapters`. */
  suspend fun fileChapters(bookId: String): List<BookChapter>

  fun observeSettings(bookId: String): Flow<BookSettings>

  /** Suspending because building an authenticated cover URL reads the stored credentials. */
  suspend fun coverArtUrl(coverArtId: String, sizePx: Int): String
}

/**
 * The audiobook player.
 *
 * Everything the screen *shows* is [bookPlayerUiState], which is pure and gated on the fast tier.
 * What lives here is the part that cannot be pure: resolving which book is playing, and the
 * actions.
 */
@HiltViewModel
class BookPlayerViewModel(private val controls: BookPlayerControls) : ViewModel() {

  @Inject
  constructor(
    playbackConnection: PlaybackConnection,
    audiobookRepository: AudiobookRepository,
    browseRepository: BrowseRepository,
    audiobookSnapshot: AudiobookSnapshot,
    timelineReader: BookTimelineReader,
    sleepTimerController: SleepTimerController,
    launcher: BookPlaybackLauncher,
    listeningSettings: ListeningSettings,
    bookmarkRepository: BookmarkRepository,
  ) : this(
    object : BookPlayerControls {
      override val playback: StateFlow<PlaybackState> = playbackConnection.state
      override val mediaId: Flow<String?> = playbackConnection.mediaId
      override val sleepTimer: StateFlow<SleepTimerState> = sleepTimerController.state
      override val skipLengths: Flow<SkipLengths> = listeningSettings.skipLengths
      override val bookmarks: BookmarkStore = bookmarkRepository

      override suspend fun connect() {
        playbackConnection.controller()
      }

      override suspend fun isPlaying(): Boolean = playbackConnection.controller().isPlayingOrLoading()

      override suspend fun play() = playbackConnection.controller().play()

      override suspend fun pause() = playbackConnection.controller().pause()

      // `prepare()` then `play()`; see `:feature:player`'s identical override for why not
      // `prepare()` alone.
      override suspend fun retry() {
        val controller = playbackConnection.controller()
        controller.prepare()
        controller.play()
      }

      override suspend fun currentMediaId(): String? =
        playbackConnection.controller().currentMediaItem?.mediaId

      override suspend fun currentPositionMs(): Long =
        playbackConnection.controller().currentPosition

      override suspend fun seekTo(mediaId: String, positionMs: Long) =
        launcher.seekTo(mediaId, positionMs)

      override suspend fun setSpeed(speed: Float) =
        playbackConnection.controller().setPlaybackSpeed(speed)

      // Stored, and the service re-applies it to the playing chapter at once -- see
      // `AudiobookSnapshot.settingsChanged`.
      override suspend fun setSkipSilence(bookId: String, enabled: Boolean) =
        audiobookRepository.setSkipSilence(bookId, enabled)

      override fun startSleepTimer(request: SleepTimerRequest) = sleepTimerController.start(request)

      override fun cancelSleepTimer() = sleepTimerController.cancel()

      override fun extendSleepTimer() = sleepTimerController.extend()

      override suspend fun setSkipLengths(lengths: SkipLengths) =
        listeningSettings.setSkipLengths(lengths)

      // Through `AudiobookSnapshot`, which is the same in-memory map the resume policy reads --
      // so the player and the policy cannot disagree about which book is playing. Asked once per
      // file, so it has to wait for that map: an answer from before it was read is "not a book",
      // and the screen then said "Nothing playing" over a playing book until its next file.
      override suspend fun bookIdFor(mediaId: String): String? {
        audiobookSnapshot.awaitLoaded()
        return audiobookSnapshot.itemFor(mediaId)?.bookId
      }

      override suspend fun book(bookId: String): BookSummary? = audiobookRepository.book(bookId)

      override suspend fun timeline(bookId: String): List<BookChapter> =
        timelineReader.timeline(bookId)

      override suspend fun fileChapters(bookId: String): List<BookChapter> =
        timelineReader.fileChapters(bookId)

      override fun observeSettings(bookId: String): Flow<BookSettings> =
        audiobookRepository.observeSettings(bookId)

      override suspend fun coverArtUrl(coverArtId: String, sizePx: Int): String =
        browseRepository.coverArtUrl(coverArtId, sizePx)
    },
  )

  private val book = MutableStateFlow<BookSummary?>(null)
  private val timeline = MutableStateFlow<List<BookChapter>>(emptyList())
  private val settings = MutableStateFlow(BookSettings.default(""))
  private val bookmarks = BookmarkEditor(controls.bookmarks, viewModelScope)

  /** The book [timeline] belongs to. */
  private var shownBookId: String? = null

  /** False while a book's chapters are being read. */
  private val chaptersRead = MutableStateFlow(true)

  private val loaded: Flow<LoadedBook> =
    combine(book, timeline, settings, controls.skipLengths, bookmarks.edits, ::loadedBook)

  val uiState: StateFlow<BookPlayerUiState> = combine(
    controls.playback,
    controls.sleepTimer,
    loaded,
    ::bookPlayerUiState,
  ).stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
    initialValue = BookPlayerUiState.NothingPlaying,
  )

  init {
    // Without this the flow never emits and the screen renders "Nothing playing" while audio is
    // audibly playing. `PlayerViewModel` carries the same line for the same measured reason.
    viewModelScope.launch { controls.connect() }

    // **`collectLatest`, not `collect`.** The inner `observeSettings` collection never returns, so
    // a plain `collect` would leave the previous book's settings collector alive and the two would
    // fight over `settings.value` every time a listener moved between books.
    viewModelScope.launch {
      // For as long as the app lives, so not off [BookPlayerControls.playback].
      controls.mediaId
        .distinctUntilChanged()
        .collectLatest { mediaId -> loadBookFor(mediaId) }
    }
  }

  /**
   * The two `null`s here are different facts and neither may be folded into the other. A `null`
   * [mediaId] is "nothing is loaded"; a `null` book id is "something is loaded and it is not an
   * audiobook" -- a music track, reachable the instant a listener plays a song with this screen
   * still on the back stack. Both clear the same fields, which is why folding them looks free.
   */
  private suspend fun loadBookFor(mediaId: String?) {
    val bookId = mediaId?.let { controls.bookIdFor(it) }
    bookmarks.show(bookId)
    if (bookId == null) {
      book.value = null
      timeline.value = emptyList()
      settings.value = BookSettings.default("")
      shownBookId = null
      chaptersRead.value = true
      return
    }
    chaptersRead.value = false
    // Per book, not per file: this runs again at every file boundary, and the chapters already
    // read are the better answer.
    if (shownBookId != bookId) timeline.value = controls.fileChapters(bookId)
    shownBookId = bookId
    book.value = controls.book(bookId)
    readTimeline(bookId)?.let { timeline.value = it }
    chaptersRead.value = true
    controls.observeSettings(bookId).collect { settings.value = it }
  }

  /**
   * The chapter read, and the `catch` that stops it killing the app.
   *
   * `ChapterReader` fetches a file's `moov` atom over HTTP and throws when it cannot -- an
   * unreachable server, a stalled range request. This runs inside a bare `viewModelScope.launch`
   * (the `collectLatest` in `init`), and an exception out of one of those reaches the thread's
   * default handler: `viewModelScope`'s `SupervisorJob` keeps the *scope* alive, not the process.
   * So a book that started playing while the server was asleep used to **crash Nitrosonic** from this
   * line, with the audio already running.
   *
   * `null`, which leaves the timeline as it was: the files of the book, or the chapters an earlier
   * read of the same book found. Not a state of its own, because everything a listener needs to
   * keep listening survives, which is the same ruling `BookUiState.Chapters` makes on the book
   * screen -- there it is worth a sentence and a retry because a chapter *list* is the point of
   * that screen; here nothing would be added by saying it.
   *
   * The settings collection below is deliberately outside this: it is a Room flow that does not
   * fail, and folding it in would tie a listener's speed to their server being awake.
   *
   * `CancellationException` is rethrown first, as `SyncEngine.syncIfStale` does for the same
   * reason -- `collectLatest` cancels this body every time the media id changes, and swallowing
   * that would go on and publish this book's settings over the book that replaced it.
   */
  private suspend fun readTimeline(bookId: String): List<BookChapter>? = try {
    controls.timeline(bookId)
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    null
  }

  /**
   * The transport button, and **after a failure it retries rather than doing nothing**.
   *
   * The audiobook half of the same defect `:feature:player`'s `PlayerViewModel.playPause` carries,
   * and worth fixing at both sites rather than one: this is the screen a listener is on for hours,
   * and a book that fails halfway through a chapter is exactly when "the app just stopped" gets
   * reported.
   */
  fun playPause() {
    viewModelScope.launch {
      when {
        controls.playback.value.failure != null -> controls.retry()
        controls.isPlaying() -> controls.pause()
        else -> controls.play()
      }
    }
  }

  fun nextChapter() = seekToChapter { chapters, current, _ -> BookTimeline.next(chapters, current) }

  fun previousChapter() = seekToChapter { chapters, current, positionInItemMs ->
    BookTimeline.previous(chapters, current, positionInItemMs)
  }

  fun seekTo(chapter: BookChapter) {
    viewModelScope.launch { controls.seekTo(chapter.mediaId, chapter.startInItemMs) }
  }

  fun seekTo(bookmark: Bookmark) {
    viewModelScope.launch { controls.seekTo(bookmark.mediaId, bookmark.positionMs) }
  }

  /**
   * The chapter's slider, let go at [positionMs] into [chapter].
   *
   * The chapter is the one the slider was drawn for. The next one can begin under a finger that is
   * still down, and the point it chose was in the old one. `null` is "no chapters known", when the
   * slider is the file.
   */
  fun seekInChapter(chapter: BookChapter?, positionMs: Long) {
    viewModelScope.launch {
      if (chapter == null) {
        controls.currentMediaId()?.let { controls.seekTo(it, positionMs) }
      } else {
        controls.seekTo(chapter.mediaId, chapter.startInItemMs + positionMs)
      }
    }
  }

  /**
   * The skip buttons, across the edge of a file and held to the ends of the book.
   *
   * Reads [BookPlayerControls.currentPositionMs] rather than `uiState`, because `uiState` carries
   * the position **inside the chapter** and a book's chapter rarely starts at zero. Nudging from
   * that number is off by the chapter's own start on every chapter but the first -- silently, and
   * only on books whose chapters are tagged.
   */
  fun nudge(byMs: Long) {
    viewModelScope.launch {
      val mediaId = controls.currentMediaId() ?: return@launch
      val target =
        BookTimeline.offset(timeline.value, mediaId, controls.currentPositionMs(), byMs)
      controls.seekTo(target.mediaId, target.positionInItemMs)
    }
  }

  fun setSkipLengths(lengths: SkipLengths) {
    viewModelScope.launch { controls.setSkipLengths(lengths) }
  }

  /**
   * Set on the **player**, not in the database. `BookSpeedController` hears
   * `onPlaybackParametersChanged` and persists it against the right book -- which is also what
   * makes a speed change from a car or a watch stick without this screen being involved.
   *
   * Clamped here as well as there, because `ExoPlayer.setPlaybackSpeed(NaN)` throws from inside a
   * listener callback and surfaces as playback dying with no message.
   */
  fun setSpeed(speed: Float) {
    viewModelScope.launch { controls.setSpeed(BookSettings.clampSpeed(speed)) }
  }

  /** A point on the whole-book scrubber, which can be in another file than the one playing. */
  fun seekBook(bookMs: Long) {
    val seek = BookTimeline.locate(timeline.value, bookMs) ?: return
    viewModelScope.launch { controls.seekTo(seek.mediaId, seek.positionInItemMs) }
  }

  fun setSkipSilence(enabled: Boolean) {
    // One decision, not `book.value?.bookId ?: return`: `bookId` is never null, so that form adds a
    // second branch no test can reach and holds this class's BRANCH floor at 9/10.
    val bookId = (book.value ?: return).bookId
    viewModelScope.launch { controls.setSkipSilence(bookId, enabled) }
  }

  fun startSleepTimer(request: SleepTimerRequest) = controls.startSleepTimer(request)

  fun cancelSleepTimer() = controls.cancelSleepTimer()

  fun extendSleepTimer() = controls.extendSleepTimer()

  /**
   * Marks where the player is **now**. The note is typed afterwards with the book still talking, and
   * the place the listener meant is the one they tapped at.
   */
  fun beginBookmark() {
    val bookId = (book.value ?: return).bookId
    viewModelScope.launch {
      val mediaId = controls.currentMediaId() ?: return@launch
      bookmarks.begin(BookmarkDraft(bookId, mediaId, controls.currentPositionMs()))
    }
  }

  fun saveBookmark(note: String) = bookmarks.save(note)

  fun discardBookmark() = bookmarks.discard()

  fun deleteBookmark(bookmark: Bookmark) = bookmarks.delete(bookmark)

  fun undoDeleteBookmark() = bookmarks.undoDelete()

  suspend fun coverArtUrl(coverArtId: String, sizePx: Int): String =
    controls.coverArtUrl(coverArtId, sizePx)

  /**
   * "Until the end of this chapter", turned into the position the timer actually takes.
   *
   * The timer is given a `mediaId` as well as a position on purpose (see [SleepTimerRequest]): a
   * position with no item attached is a position in whatever happens to be playing when the tick
   * fires, so a book that advanced to its next file would keep counting toward a mark belonging to
   * the file before it.
   *
   * It waits for the chapters when they are still being read, and stops at the end of the file when
   * there are none to be had. It used to do nothing in both cases and say nothing about it, on the
   * one control whose failure is noticed the next morning.
   */
  fun endOfChapterTimer() {
    viewModelScope.launch {
      chaptersRead.first { it }
      val mediaId = controls.currentMediaId() ?: return@launch
      val chapters = timeline.value
      val chapter = BookTimeline.chapterAt(chapters, mediaId, controls.currentPositionMs())
      val endMs = chapter?.endInItemMs ?: controls.playback.value.durationMs
      // Nothing has measured the file yet, so its end is not known either.
      if (endMs <= 0L) return@launch
      controls.startSleepTimer(
        SleepTimerRequest.UntilPosition(
          mediaId = mediaId,
          positionMs = endMs,
          chapterEnds = chapters.map { StopMark(it.mediaId, it.endInItemMs) },
        ),
      )
    }
  }

  /**
   * The one place chapter navigation happens.
   *
   * Note which position is handed to [BookTimeline]: the **in-item** position, not the book
   * position. `previous` compares it against the chapter's `startInItemMs` to choose between
   * "restart this chapter" and "go to the one before it", and a book position there makes that
   * comparison wrong for every file after the first.
   */
  private fun seekToChapter(
    pick: (List<BookChapter>, BookChapter?, Long) -> BookChapter?,
  ) {
    viewModelScope.launch {
      val mediaId = controls.currentMediaId() ?: return@launch
      val positionInItemMs = controls.currentPositionMs()
      val current = BookTimeline.chapterAt(timeline.value, mediaId, positionInItemMs)
      val target = pick(timeline.value, current, positionInItemMs) ?: return@launch
      controls.seekTo(target.mediaId, target.startInItemMs)
    }
  }

  private companion object {
    const val STOP_TIMEOUT_MILLIS = 5_000L
  }
}
