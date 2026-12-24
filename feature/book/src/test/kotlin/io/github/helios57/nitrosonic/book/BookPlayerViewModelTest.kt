package io.github.helios57.nitrosonic.book

import androidx.media3.common.MediaMetadata
import io.github.helios57.nitrosonic.media.BookChapter
import io.github.helios57.nitrosonic.media.PlaybackFailure
import io.github.helios57.nitrosonic.media.PlaybackState
import io.github.helios57.nitrosonic.model.BookSettings
import io.github.helios57.nitrosonic.model.BookSummary
import io.github.helios57.nitrosonic.model.Bookmark
import io.github.helios57.nitrosonic.model.SkipLengths
import io.github.helios57.nitrosonic.model.SleepTimerRequest
import io.github.helios57.nitrosonic.model.SleepTimerState
import io.github.helios57.nitrosonic.model.StopMark
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * [BookPlayerViewModel]'s own logic, on the JVM, over the [BookPlayerControls] seam.
 *
 * The fake keeps **the player's own answers separate from the last published snapshot**, because
 * that is the distinction the class exists to respect: `PlaybackConnection` samples on a 250 ms
 * ticker, and a `+30 s` computed from a stale snapshot moves by the wrong amount every time a
 * listener taps twice quickly.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BookPlayerViewModelTest {

  private val chapters = listOf(
    BookChapter(0, "Prologue", "m4b", 0, 0, 4_000, 0),
    BookChapter(1, "The Long Middle", "m4b", 0, 4_000, 9_000, 4_000),
    BookChapter(2, "A Turn", "m4b", 0, 9_000, 15_000, 9_000),
  )

  private val book = BookSummary(
    bookId = "book", libraryId = 2, title = "Second Book", author = "Second Author",
    coverArtId = "art", fileCount = 1, durationMs = 15_000, positionMs = 0, isFinished = false,
    lastPlayedAtEpochMs = 0L,
  )

  private val otherBook = book.copy(bookId = "other", title = "Another Book", coverArtId = "art-2")

  private class FakeControls : BookPlayerControls {
    val calls = mutableListOf<String>()

    private val published = MutableStateFlow(PlaybackState.NOTHING_PLAYING)
    override val playback: StateFlow<PlaybackState> = published
    override val mediaId = MutableStateFlow<String?>(null)

    /** How many are watching the position, the screen included. */
    val watching: Int get() = published.subscriptionCount.value

    private val timer = MutableStateFlow<SleepTimerState>(SleepTimerState.Off)
    override val sleepTimer: StateFlow<SleepTimerState> = timer

    override val skipLengths = MutableStateFlow(SkipLengths())

    override val bookmarks = FakeBookmarkStore()

    fun publish(state: PlaybackState) {
      mediaId.value = state.mediaId
      published.value = state
    }

    fun publishTimer(state: SleepTimerState) {
      timer.value = state
    }

    /** What the **player** answers, deliberately independent of [playback]'s last snapshot. */
    var playerIsPlaying = false
    var playerMediaId: String? = null
    var playerPositionMs = 0L

    var booksByMediaId: Map<String, String> = emptyMap()
    var booksById: Map<String, BookSummary> = emptyMap()
    var timelines: Map<String, List<BookChapter>> = emptyMap()
    var fileChapters: Map<String, List<BookChapter>> = emptyMap()
    val settings = mutableMapOf<String, MutableStateFlow<BookSettings>>()

    fun settingsFor(bookId: String): MutableStateFlow<BookSettings> =
      settings.getOrPut(bookId) { MutableStateFlow(BookSettings.default(bookId)) }

    override suspend fun connect() {
      calls += "connect"
    }

    override suspend fun isPlaying(): Boolean {
      calls += "isPlaying"
      return playerIsPlaying
    }

    override suspend fun play() {
      calls += "play"
    }

    override suspend fun pause() {
      calls += "pause"
    }

    override suspend fun retry() {
      calls += "retry"
    }

    override suspend fun currentMediaId(): String? = playerMediaId

    override suspend fun currentPositionMs(): Long = playerPositionMs

    override suspend fun seekTo(mediaId: String, positionMs: Long) {
      calls += "seekTo($mediaId, $positionMs)"
    }

    override suspend fun setSpeed(speed: Float) {
      calls += "setSpeed($speed)"
    }

    override suspend fun setSkipSilence(bookId: String, enabled: Boolean) {
      calls += "setSkipSilence($bookId, $enabled)"
    }

    override fun startSleepTimer(request: SleepTimerRequest) {
      calls += "startSleepTimer($request)"
    }

    override fun cancelSleepTimer() {
      calls += "cancelSleepTimer"
    }

    override fun extendSleepTimer() {
      calls += "extendSleepTimer"
    }

    override suspend fun setSkipLengths(lengths: SkipLengths) {
      calls += "setSkipLengths(${lengths.backSeconds}, ${lengths.forwardSeconds})"
      skipLengths.value = lengths
    }

    override suspend fun bookIdFor(mediaId: String): String? = booksByMediaId[mediaId]

    override suspend fun book(bookId: String): BookSummary? = booksById[bookId]

    /** Set it, and the chapter read throws, as it does against a server that is not answering. */
    var timelineFails = false

    /** Set it, and the chapter read waits for it, as it does on a slow server. */
    var timelineHeld: CompletableDeferred<Unit>? = null

    override suspend fun fileChapters(bookId: String): List<BookChapter> =
      fileChapters[bookId].orEmpty()

    override suspend fun timeline(bookId: String): List<BookChapter> {
      timelineHeld?.await()
      if (timelineFails) throw IOException("the server is not reachable")
      return timelines[bookId].orEmpty()
    }

    override fun observeSettings(bookId: String): Flow<BookSettings> = settingsFor(bookId)

    override suspend fun coverArtUrl(coverArtId: String, sizePx: Int): String =
      "https://host/art?id=$coverArtId&size=$sizePx"
  }

  private val dispatcher = StandardTestDispatcher()

  @BeforeEach
  fun setUp() = Dispatchers.setMain(dispatcher)

  @AfterEach
  fun tearDown() = Dispatchers.resetMain()

  private fun TestScope.warm(controls: BookPlayerControls): BookPlayerViewModel {
    val viewModel = BookPlayerViewModel(controls)
    backgroundScope.launch { viewModel.uiState.collect {} }
    return viewModel
  }

  private fun controls(): FakeControls = FakeControls().apply {
    booksByMediaId = mapOf("m4b" to "book", "p1" to "other")
    booksById = mapOf("book" to book, "other" to otherBook)
    timelines = mapOf("book" to chapters, "other" to emptyList())
  }

  private fun playing(mediaId: String, positionMs: Long, speed: Float = 1.0f) =
    PlaybackState.NOTHING_PLAYING.copy(
      isPlaying = true, mediaId = mediaId, title = mediaId, positionMs = positionMs,
      durationMs = 15_000, mediaType = MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER, speed = speed,
    )

  private fun BookPlayerViewModel.content(): BookPlayerUiState.Content =
    uiState.value as BookPlayerUiState.Content

  @Test
  fun `before anything plays the screen says nothing is playing`() = runTest(dispatcher) {
    val viewModel = warm(controls())
    advanceUntilIdle()

    assertThat(viewModel.uiState.value).isEqualTo(BookPlayerUiState.NothingPlaying)
  }

  /**
   * Connecting is what starts the state flowing at all. Without it the screen renders
   * `NothingPlaying` forever while audio is audibly playing -- a bug with no test to fail, since
   * every other assertion here publishes state through the fake directly.
   */
  @Test
  fun `constructing the view model connects to the session`() = runTest(dispatcher) {
    val controls = controls()
    warm(controls)
    advanceUntilIdle()

    assertThat(controls.calls).containsExactly("connect")
  }

  @Test
  fun `a playing book resolves its own summary, chapters and settings`() = runTest(dispatcher) {
    val controls = controls()
    controls.settingsFor("book").value = BookSettings("book", 1.4f, skipSilence = true)
    val viewModel = warm(controls)

    controls.publish(playing("m4b", 5_000, speed = 1.4f))
    advanceUntilIdle()

    val content = viewModel.content()
    assertThat(content.bookTitle).isEqualTo("Second Book")
    assertThat(content.chapterTitle).isEqualTo("The Long Middle")
    assertThat(content.chapterCount).isEqualTo(3)
    assertThat(content.skipSilence).isTrue
    assertThat(content.speed).isEqualTo(1.4f)
  }

  @Test
  fun `with the screen gone the book is still followed and the position is not`() = runTest(dispatcher) {
    // The view model lives as long as the activity. Following the book through the playback state
    // kept the position being read four times a second for the rest of the day, music included.
    val controls = FakeControls().apply {
      booksByMediaId = mapOf("part-1" to "book")
      booksById = mapOf("book" to book)
    }
    BookPlayerViewModel(controls)
    controls.publish(PlaybackState.NOTHING_PLAYING.copy(mediaId = "part-1", isPlaying = true))
    advanceUntilIdle()

    assertThat(controls.watching).isZero()
    assertThat(controls.settings).containsKey("book")
  }

  @Test
  fun `a chapter read that throws leaves the book playing instead of killing the app`() =
    runTest(dispatcher) {
      // The second half of the same defect as `BookViewModel`'s. This read happens inside the
      // `collectLatest` in `init` -- a bare `viewModelScope.launch` -- so an `ExecutionException`
      // out of `ChapterReader` reached the thread's default uncaught handler and killed the
      // process, with the audio already playing.
      //
      // Measured with the `catch` removed, and the failure is not the one you would predict: it
      // goes red at **`skipSilence`**, because the throw abandons `loadBookFor` before
      // `observeSettings` is ever collected, so the book plays at the default speed with the
      // listener's own settings never read. `runTest` does not report the throw itself -- see
      // `BookViewModelTest`'s note for why -- so the settings that never arrive are what a
      // fast-tier test can actually stand on.
      val controls = controls()
      controls.timelineFails = true
      controls.settingsFor("book").value = BookSettings("book", 1.4f, skipSilence = true)
      val viewModel = warm(controls)

      controls.publish(playing("m4b", 5_000, speed = 1.4f))
      advanceUntilIdle()

      val content = viewModel.content()
      // No chapters, and no state of its own for that: this screen already renders a book with an
      // empty timeline as a transport with no chapter marks, which is everything a listener needs
      // to keep listening.
      assertThat(content.chapterCount).isZero
      assertThat(content.bookTitle).isEqualTo("Second Book")
      // And the settings collection still ran. The `catch` wraps the chapter read alone, so a
      // listener's speed does not depend on their server being awake -- a `try` around the whole
      // body would leave this at the default and pass every assertion above it.
      assertThat(content.skipSilence).isTrue
      assertThat(content.speed).isEqualTo(1.4f)
    }

  @Test
  fun `a track that is not an audiobook leaves the book player with nothing to show`() =
    runTest(dispatcher) {
      // Reachable with this screen still on the back stack: a listener opens the book player, then
      // starts a song from a car or a watch. Folding this into "nothing is loaded" is what makes
      // a `book!!` look safe.
      val controls = controls()
      val viewModel = warm(controls)

      controls.publish(playing("a-song", 1_000))
      advanceUntilIdle()

      assertThat(viewModel.uiState.value).isEqualTo(BookPlayerUiState.NothingPlaying)
    }

  @Test
  fun `a book that stops playing clears the book rather than leaving the last one on screen`() =
    runTest(dispatcher) {
      val controls = controls()
      val viewModel = warm(controls)

      controls.publish(playing("m4b", 5_000))
      advanceUntilIdle()
      assertThat(viewModel.uiState.value).isInstanceOf(BookPlayerUiState.Content::class.java)

      controls.publish(PlaybackState.NOTHING_PLAYING)
      advanceUntilIdle()
      assertThat(viewModel.uiState.value).isEqualTo(BookPlayerUiState.NothingPlaying)
    }

  /**
   * `collectLatest`, not `collect`, on the outer media-id flow. The inner `observeSettings`
   * collection never returns, so a plain `collect` leaves the previous book's collector alive and
   * the two fight over one field every time a listener moves between books -- visible as a speed
   * that flickers back to the other book's whenever that row is written.
   */
  @Test
  fun `switching books stops listening to the previous book's settings`() = runTest(dispatcher) {
    val controls = controls()
    val viewModel = warm(controls)

    controls.publish(playing("m4b", 1_000))
    advanceUntilIdle()
    controls.publish(playing("p1", 0))
    advanceUntilIdle()
    assertThat(viewModel.content().bookTitle).isEqualTo("Another Book")

    // The FIRST book's row changes, after the switch. A surviving collector writes it into the
    // field the second book is being rendered from.
    controls.settingsFor("book").value = BookSettings("book", 2.5f, skipSilence = true)
    advanceUntilIdle()

    assertThat(viewModel.content().skipSilence).isFalse
  }

  @Test
  fun `play pause asks the player what it is doing, not the last sampled snapshot`() =
    runTest(dispatcher) {
      // The two are set to disagree. `PlaybackConnection` samples on a 250 ms ticker, so a second
      // tap inside that window against a stale snapshot toggles the wrong way -- the classic
      // "pause, tap again, and it pauses again".
      val controls = controls()
      val viewModel = warm(controls)
      controls.publish(playing("m4b", 1_000))
      controls.playerIsPlaying = false
      advanceUntilIdle()
      controls.calls.clear()

      viewModel.playPause()
      advanceUntilIdle()

      assertThat(controls.calls).containsExactly("isPlaying", "play")
    }

  @Test
  fun `play pause pauses a playing player`() = runTest(dispatcher) {
    val controls = controls()
    val viewModel = warm(controls)
    controls.playerIsPlaying = true
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.playPause()
    advanceUntilIdle()

    // `containsExactly`: an implementation that called both would satisfy a `contains("pause")`
    // while making the button do nothing visible.
    assertThat(controls.calls).containsExactly("isPlaying", "pause")
  }

  /**
   * **The transport button on a failed book re-prepares the player.**
   *
   * `play()` on a player Media3 has moved to `STATE_IDLE` sets `playWhenReady` and returns; nothing
   * plays and nothing is reported. On this screen that is the worst version of the defect -- a book
   * is what a listener has running for hours, and a chapter that fails halfway through is exactly
   * the "the app just stopped" report.
   *
   * `containsExactly("retry")`, so nothing asks the player what it is doing first: that is a round
   * trip whose answer cannot change the decision.
   */
  @Test
  fun `play on a failed book re-prepares the player rather than doing nothing`() =
    runTest(dispatcher) {
      val controls = controls()
      val viewModel = warm(controls)
      controls.publish(
        playing("m4b", 1_000).copy(isPlaying = false, failure = PlaybackFailure.Connection),
      )
      advanceUntilIdle()
      controls.calls.clear()

      viewModel.playPause()
      advanceUntilIdle()

      assertThat(controls.calls).containsExactly("retry")
    }

  /** The failure reaches the screen, which is the half a listener actually sees. */
  @Test
  fun `a failed book carries why onto the player screen`() = runTest(dispatcher) {
    val controls = controls()
    val viewModel = warm(controls)
    controls.booksByMediaId = mapOf("m4b" to book.bookId)
    controls.booksById = mapOf(book.bookId to book)
    controls.publish(playing("m4b", 1_000).copy(failure = PlaybackFailure.Server))
    advanceUntilIdle()

    assertThat(viewModel.content().failure).isEqualTo(PlaybackFailure.Server)
  }

  @Test
  fun `dragging the whole-book scrubber seeks to that point of the book`() = runTest(dispatcher) {
    val controls = controls()
    val viewModel = warm(controls)
    controls.publish(playing("m4b", 5_000))
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.seekBook(12_500)
    advanceUntilIdle()

    assertThat(controls.calls).containsExactly("seekTo(m4b, 12500)")
  }

  @Test
  fun `skip silence is stored against the book that is playing`() = runTest(dispatcher) {
    val controls = controls()
    val viewModel = warm(controls)
    controls.publish(playing("m4b", 5_000))
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.setSkipSilence(true)
    advanceUntilIdle()

    assertThat(controls.calls).containsExactly("setSkipSilence(book, true)")
  }

  @Test
  fun `next chapter seeks to the start of the following chapter`() = runTest(dispatcher) {
    val controls = controls()
    val viewModel = warm(controls)
    controls.publish(playing("m4b", 5_000))
    controls.playerMediaId = "m4b"
    controls.playerPositionMs = 5_000
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.nextChapter()
    advanceUntilIdle()

    assertThat(controls.calls).containsExactly("seekTo(m4b, 9000)")
  }

  @Test
  fun `previous chapter restarts this chapter before it leaves it`() = runTest(dispatcher) {
    // Two observations of one control, and they are the whole reason `previous` takes a position.
    // Well into a chapter it restarts that chapter; just inside its start it goes back one.
    val controls = controls()
    val viewModel = warm(controls)
    controls.publish(playing("m4b", 8_000))
    controls.playerMediaId = "m4b"
    controls.playerPositionMs = 8_000
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.previousChapter()
    advanceUntilIdle()
    assertThat(controls.calls).containsExactly("seekTo(m4b, 4000)")

    controls.calls.clear()
    controls.playerPositionMs = 4_100
    viewModel.previousChapter()
    advanceUntilIdle()
    assertThat(controls.calls).containsExactly("seekTo(m4b, 0)")
  }

  @Test
  fun `the scrubber and skip silence with nothing loaded touch the player not at all`() =
    runTest(dispatcher) {
      // No book means no timeline to locate a point in and no book to store a setting against.
      // Either call reaching the controls would seek a music track, or file a setting under "".
      val controls = controls()
      val viewModel = warm(controls)
      advanceUntilIdle()
      controls.calls.clear()

      viewModel.seekBook(12_500)
      viewModel.setSkipSilence(true)
      advanceUntilIdle()

      assertThat(controls.calls).isEmpty()
    }

  @Test
  fun `chapter navigation with nothing loaded touches the player not at all`() =
    runTest(dispatcher) {
      val controls = controls()
      val viewModel = warm(controls)
      advanceUntilIdle()
      controls.calls.clear()

      viewModel.nextChapter()
      viewModel.previousChapter()
      advanceUntilIdle()

      assertThat(controls.calls).isEmpty()
    }

  @Test
  fun `next chapter at the end of the book seeks nowhere`() = runTest(dispatcher) {
    // `BookTimeline.next` answers null past the last chapter, and a `!!` there is a crash the
    // listener reaches by finishing a book.
    val controls = controls()
    val viewModel = warm(controls)
    controls.publish(playing("m4b", 14_000))
    controls.playerMediaId = "m4b"
    controls.playerPositionMs = 14_000
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.nextChapter()
    advanceUntilIdle()

    assertThat(controls.calls).isEmpty()
  }

  @Test
  fun `tapping a chapter seeks to that chapter's own item and offset`() = runTest(dispatcher) {
    // Two disjoint observations: a `seekTo` that passed the first chapter, or a constant zero
    // offset, looks correct on screen and sends every listener to the prologue.
    val controls = controls()
    val viewModel = warm(controls)
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.seekTo(chapters[2])
    advanceUntilIdle()
    assertThat(controls.calls).containsExactly("seekTo(m4b, 9000)")

    controls.calls.clear()
    viewModel.seekTo(chapters[0])
    advanceUntilIdle()
    assertThat(controls.calls).containsExactly("seekTo(m4b, 0)")
  }

  /**
   * The nudge reads the **player's** position, not the position inside the chapter that `uiState`
   * carries. A book's chapter rarely starts at zero, so nudging from the in-chapter number is off
   * by the chapter's own start on every chapter but the first -- silently, and only on books whose
   * chapters are tagged. The fixture below has the two disagree by 4 000 ms for that reason.
   */
  @Test
  fun `a nudge moves the player's own position, forwards and back`() = runTest(dispatcher) {
    val controls = controls()
    controls.timelines = mapOf("book" to chapters.map { if (it.index == 2) it.copy(endInItemMs = 60_000) else it })
    val viewModel = warm(controls)
    controls.publish(playing("m4b", 5_000))
    controls.playerMediaId = "m4b"
    controls.playerPositionMs = 5_000
    advanceUntilIdle()
    assertThat(viewModel.content().positionInChapterMs).isEqualTo(1_000L)
    controls.calls.clear()

    viewModel.nudge(30_000L)
    advanceUntilIdle()
    assertThat(controls.calls).containsExactly("seekTo(m4b, 35000)")

    controls.calls.clear()
    viewModel.nudge(-3_000L)
    advanceUntilIdle()
    assertThat(controls.calls).containsExactly("seekTo(m4b, 2000)")
  }

  @Test
  fun `a nudge back past the start of the item is clamped to zero`() = runTest(dispatcher) {
    // With no chapters known, which is every single-file book until they are read.
    val controls = controls()
    val viewModel = warm(controls)
    controls.playerMediaId = "m4b"
    controls.playerPositionMs = 1_000
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.nudge(-30_000L)
    advanceUntilIdle()

    // Not -29 000. `MediaController.seekTo` with a negative is undefined.
    assertThat(controls.calls).containsExactly("seekTo(m4b, 0)")
  }

  /** The files of a book of many, each its own chapter. */
  private val parts = listOf(
    BookChapter(0, "One", "p1", 0, 0, 40_000, 0),
    BookChapter(1, "Two", "p2", 1, 0, 60_000, 40_000),
  )

  private fun partsControls(): FakeControls = controls().apply {
    booksByMediaId = mapOf("p1" to "other", "p2" to "other")
    timelines = mapOf("other" to parts)
    playerMediaId = "p2"
    playerPositionMs = 5_000
  }

  @Test
  fun `a nudge back crosses into the file before this one`() = runTest(dispatcher) {
    // Five seconds into the second file, thirty back. Held to the file it went back five.
    val controls = partsControls()
    val viewModel = warm(controls)
    controls.publish(playing("p2", 5_000))
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.nudge(-30_000L)
    advanceUntilIdle()

    assertThat(controls.calls).containsExactly("seekTo(p1, 15000)")
  }

  @Test
  fun `a nudge with nothing loaded touches the player not at all`() = runTest(dispatcher) {
    val controls = controls()
    val viewModel = warm(controls)
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.nudge(30_000L)
    advanceUntilIdle()

    assertThat(controls.calls).isEmpty()
  }

  @Test
  fun `the chapter's slider seeks inside the chapter it was drawn for`() = runTest(dispatcher) {
    val controls = controls()
    val viewModel = warm(controls)
    controls.playerMediaId = "m4b"
    controls.playerPositionMs = 5_000
    controls.publish(playing("m4b", 5_000))
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.seekInChapter(chapters[1], 2_000)
    advanceUntilIdle()
    assertThat(controls.calls).containsExactly("seekTo(m4b, 6000)")

    // The audio has run on into the last chapter under the finger. The point is still in the one
    // the finger went down on.
    controls.calls.clear()
    controls.playerPositionMs = 9_500
    viewModel.seekInChapter(chapters[1], 4_000)
    advanceUntilIdle()
    assertThat(controls.calls).containsExactly("seekTo(m4b, 8000)")
  }

  @Test
  fun `with no chapters the slider is the file that is playing`() = runTest(dispatcher) {
    val controls = controls()
    val viewModel = warm(controls)
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.seekInChapter(null, 2_000)
    advanceUntilIdle()
    assertThat(controls.calls).isEmpty()

    controls.playerMediaId = "p1"
    viewModel.seekInChapter(null, 2_000)
    advanceUntilIdle()
    assertThat(controls.calls).containsExactly("seekTo(p1, 2000)")
  }

  @Test
  fun `the whole-book position is right before the chapters have been read`() = runTest(dispatcher) {
    // The files of the book are in Room and are known at once. Without them the second file counted
    // as the book from its first second.
    val controls = partsControls()
    controls.fileChapters = mapOf("other" to parts)
    controls.timelineHeld = CompletableDeferred()
    val viewModel = warm(controls)

    controls.publish(playing("p2", 5_000))
    advanceUntilIdle()

    assertThat(viewModel.content().bookPositionMs).isEqualTo(45_000L)
    assertThat(viewModel.content().chapterTitle).isEqualTo("Two")
  }

  @Test
  fun `the next file keeps the chapters already read, also when reading them again fails`() =
    runTest(dispatcher) {
      val controls = partsControls()
      controls.timelines = mapOf("other" to parts.map { it.copy(title = "Read ${it.title}") })
      controls.fileChapters = mapOf("other" to parts)
      val viewModel = warm(controls)
      controls.publish(playing("p1", 1_000))
      advanceUntilIdle()
      assertThat(viewModel.content().chapterTitle).isEqualTo("Read One")

      controls.timelineFails = true
      controls.publish(playing("p2", 1_000))
      advanceUntilIdle()

      assertThat(viewModel.content().chapterTitle).isEqualTo("Read Two")
    }

  @Test
  fun `the skip lengths shown are the stored ones, and choosing one stores it`() =
    runTest(dispatcher) {
      val controls = controls()
      val viewModel = warm(controls)
      controls.publish(playing("m4b", 5_000))
      advanceUntilIdle()
      assertThat(viewModel.content().skipLengths).isEqualTo(SkipLengths())
      controls.calls.clear()

      viewModel.setSkipLengths(SkipLengths(backSeconds = 10, forwardSeconds = 45))
      advanceUntilIdle()

      assertThat(controls.calls).containsExactly("setSkipLengths(10, 45)")
      assertThat(viewModel.content().skipLengths)
        .isEqualTo(SkipLengths(backSeconds = 10, forwardSeconds = 45))
    }

  @Test
  fun `a bookmark is where the listener tapped, not where the book was when they had typed`() =
    runTest(dispatcher) {
      val controls = controls()
      val viewModel = warm(controls)
      controls.publish(playing("m4b", 5_000))
      controls.playerMediaId = "m4b"
      // The player is ahead of the last published snapshot, as it is between two samples.
      controls.playerPositionMs = 5_200
      advanceUntilIdle()

      viewModel.beginBookmark()
      advanceUntilIdle()
      assertThat(viewModel.content().bookmarkDraftPlace).isEqualTo("The Long Middle, 0:05")

      controls.playerPositionMs = 11_000
      viewModel.saveBookmark("The letter")
      advanceUntilIdle()

      assertThat(controls.bookmarks.calls).containsExactly("add(book, m4b, 5200, The letter)")
      assertThat(viewModel.content().bookmarkDraftPlace).isNull()
      assertThat(viewModel.content().bookmarks.map { it.title }).containsExactly("The letter")
    }

  @Test
  fun `a bookmark not saved is not kept`() = runTest(dispatcher) {
    val controls = controls()
    val viewModel = warm(controls)
    controls.publish(playing("m4b", 5_000))
    controls.playerMediaId = "m4b"
    advanceUntilIdle()

    viewModel.beginBookmark()
    advanceUntilIdle()
    viewModel.discardBookmark()
    advanceUntilIdle()

    assertThat(viewModel.content().bookmarkDraftPlace).isNull()
    assertThat(controls.bookmarks.calls).isEmpty()
  }

  @Test
  fun `there is nothing to bookmark without a book, or before the player has a file`() =
    runTest(dispatcher) {
      val controls = controls()
      val viewModel = warm(controls)
      controls.playerMediaId = "m4b"
      advanceUntilIdle()
      viewModel.beginBookmark()
      advanceUntilIdle()

      controls.playerMediaId = null
      controls.publish(playing("m4b", 5_000))
      advanceUntilIdle()
      viewModel.beginBookmark()
      advanceUntilIdle()

      assertThat(viewModel.content().bookmarkDraftPlace).isNull()
    }

  @Test
  fun `a bookmark jumps to its own file, and deleting it can be undone`() = runTest(dispatcher) {
    val controls = controls()
    val bookmark = Bookmark(1, "book", "m4b", 6_500, "", 0)
    controls.bookmarks.rows.value = listOf(bookmark)
    val viewModel = warm(controls)
    controls.publish(playing("m4b", 5_000))
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.seekTo(bookmark)
    advanceUntilIdle()
    assertThat(controls.calls).containsExactly("seekTo(m4b, 6500)")

    viewModel.deleteBookmark(bookmark)
    advanceUntilIdle()
    assertThat(viewModel.content().bookmarks).isEmpty()
    assertThat(viewModel.content().offersBookmarkUndo).isTrue

    viewModel.undoDeleteBookmark()
    advanceUntilIdle()
    assertThat(viewModel.content().bookmarks.map { it.bookmark }).containsExactly(bookmark)
  }

  @Test
  fun `the speed reaches the player, clamped`() = runTest(dispatcher) {
    // Three observations: one inside the range, one over the maximum, and a NaN. The NaN is not
    // decoration -- `ExoPlayer.setPlaybackSpeed(NaN)` throws from inside a listener callback and
    // surfaces as playback dying with no message a listener could act on.
    val controls = controls()
    val viewModel = warm(controls)
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.setSpeed(1.4f)
    viewModel.setSpeed(9.0f)
    viewModel.setSpeed(Float.NaN)
    advanceUntilIdle()

    assertThat(controls.calls).containsExactly("setSpeed(1.4)", "setSpeed(3.0)", "setSpeed(1.0)")
  }

  @Test
  fun `the sleep timer's requests and cancellation go straight through`() = runTest(dispatcher) {
    val controls = controls()
    val viewModel = warm(controls)
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.startSleepTimer(SleepTimerRequest.Duration(900_000L))
    viewModel.extendSleepTimer()
    viewModel.cancelSleepTimer()

    assertThat(controls.calls).containsExactly(
      "startSleepTimer(${SleepTimerRequest.Duration(900_000L)})",
      "extendSleepTimer",
      "cancelSleepTimer",
    )
  }

  @Test
  fun `the sleep timer's state reaches the screen`() = runTest(dispatcher) {
    val controls = controls()
    val viewModel = warm(controls)
    controls.publish(playing("m4b", 5_000))
    advanceUntilIdle()

    controls.publishTimer(SleepTimerState.Running(90_000L, untilEndOfChapter = true, isFading = false))
    advanceUntilIdle()

    assertThat(viewModel.content().sleepTimer)
      .isEqualTo(SleepTimerState.Running(90_000L, untilEndOfChapter = true, isFading = false))
  }

  @Test
  fun `end of chapter asks the timer for the end of the chapter being listened to`() =
    runTest(dispatcher) {
      // Two observations from two positions in the same file, because with one chapter "the end of
      // this chapter" and "the end of the file" are the same number.
      val controls = controls()
      val viewModel = warm(controls)
      controls.publish(playing("m4b", 5_000))
      controls.playerMediaId = "m4b"
      controls.playerPositionMs = 5_000
      advanceUntilIdle()
      controls.calls.clear()

      viewModel.endOfChapterTimer()
      advanceUntilIdle()
      // With every chapter's end, which is what the timer moves its mark to when the listener jumps.
      val ends = listOf(StopMark("m4b", 4_000L), StopMark("m4b", 9_000L), StopMark("m4b", 15_000L))
      assertThat(controls.calls)
        .containsExactly("startSleepTimer(${SleepTimerRequest.UntilPosition("m4b", 9_000L, ends)})")

      controls.calls.clear()
      controls.playerPositionMs = 10_000
      viewModel.endOfChapterTimer()
      advanceUntilIdle()
      assertThat(controls.calls)
        .containsExactly("startSleepTimer(${SleepTimerRequest.UntilPosition("m4b", 15_000L, ends)})")
    }

  @Test
  fun `the cover art url is the controls', for the id and size asked for`() = runTest(dispatcher) {
    // Two disjoint observations: a provider that ignored either argument passes one of them.
    val viewModel = warm(controls())

    assertThat(viewModel.coverArtUrl("art", 512)).isEqualTo("https://host/art?id=art&size=512")
    assertThat(viewModel.coverArtUrl("art-2", 128)).isEqualTo("https://host/art?id=art-2&size=128")
  }

  @Test
  fun `end of chapter with nothing playing starts no timer`() = runTest(dispatcher) {
    val controls = controls()
    val viewModel = warm(controls)
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.endOfChapterTimer()
    advanceUntilIdle()

    assertThat(controls.calls).isEmpty()
  }

  @Test
  fun `end of chapter asked while the chapters are being read waits for them`() =
    runTest(dispatcher) {
      // Chapter extraction is an HTTP round trip per file, so this is a second or so of every
      // book's life. The tap used to be dropped, and the listener found out in the morning.
      val controls = controls()
      val reading = CompletableDeferred<Unit>().also { controls.timelineHeld = it }
      val viewModel = warm(controls)
      controls.publish(playing("m4b", 5_000))
      controls.playerMediaId = "m4b"
      controls.playerPositionMs = 5_000
      advanceUntilIdle()
      controls.calls.clear()

      viewModel.endOfChapterTimer()
      advanceUntilIdle()
      assertThat(controls.calls).isEmpty()

      reading.complete(Unit)
      advanceUntilIdle()
      assertThat(controls.calls).hasSize(1)
      assertThat(controls.calls.single()).contains("mediaId=m4b, positionMs=9000")
    }

  @Test
  fun `end of chapter in a file with no chapters is the end of the file`() = runTest(dispatcher) {
    val controls = controls()
    val viewModel = warm(controls)
    controls.publish(playing("p1", 0))
    controls.playerMediaId = "p1"
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.endOfChapterTimer()
    advanceUntilIdle()

    assertThat(controls.calls)
      .containsExactly("startSleepTimer(${SleepTimerRequest.UntilPosition("p1", 15_000L)})")
  }

  @Test
  fun `end of chapter in a file nobody has measured starts no timer`() = runTest(dispatcher) {
    // An end at 0 is an end already passed: it would stop the book on the spot.
    val controls = controls()
    val viewModel = warm(controls)
    controls.publish(playing("p1", 0).copy(durationMs = 0L))
    controls.playerMediaId = "p1"
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.endOfChapterTimer()
    advanceUntilIdle()

    assertThat(controls.calls).isEmpty()
  }
}
