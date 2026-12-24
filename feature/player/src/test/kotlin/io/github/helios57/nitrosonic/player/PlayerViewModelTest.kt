package io.github.helios57.nitrosonic.player

import androidx.media3.common.MediaMetadata
import io.github.helios57.nitrosonic.media.PlaybackFailure
import io.github.helios57.nitrosonic.media.PlaybackState
import io.github.helios57.nitrosonic.media.QueueItem
import io.github.helios57.nitrosonic.media.QueueSnapshot
import io.github.helios57.nitrosonic.media.Repeat
import io.github.helios57.nitrosonic.model.SkipLengths
import io.github.helios57.nitrosonic.model.SleepTimerRequest
import io.github.helios57.nitrosonic.model.SleepTimerState
import io.github.helios57.nitrosonic.model.SongRating
import io.github.helios57.nitrosonic.model.StopMark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
 * [PlayerViewModel]'s own logic, on the JVM.
 *
 * It is reachable at all because the view model is constructed over [PlaybackControls] rather than
 * over `PlaybackConnection` directly — the same seam, for the same stated reason, as
 * `:feature:library`'s `LibrarySource`/`AlbumSource` and `:feature:setup`'s
 * `SetupCredentialSink`/`SetupLibrarySink`: `PlaybackConnection` is a concrete `@Inject`-
 * constructed class that binds a `MediaController` to the main `Looper`, so it cannot be
 * subclassed into a hand-written fake and constructing the real one needs a device and a running
 * media session. This project bans mock frameworks, so a seam is the only way this class's own
 * decisions can be proved anywhere but on an emulator.
 *
 * **The seam is deliberately made of primitives, not of intentions.** `play()`, `pause()` and
 * `isPlaying()` are separate members rather than one `playPause()`, because a `playPause()` on the
 * interface would move the decision this class exists to make down into the un-testable adapter —
 * the "verified at a different layer from where it is applied" defect this project records.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModelTest {

  private val playing = PlaybackState(
    isPlaying = true,
    isBuffering = false,
    mediaId = "song-1",
    title = "Track 1",
    artist = "Test Artist",
    albumTitle = "Test Album",
    artworkUri = "https://host/art-1",
    positionMs = 2_000L,
    durationMs = 5_000L,
    hasNext = true,
    hasPrevious = false,
    // A song. `mediaType` and `speed` arrived with Plan 4 Task 7's per-book speed;
    // they carry no default, deliberately, so a caller cannot silently omit the
    // field that decides whether a listener gets book controls or music ones.
    mediaType = MediaMetadata.MEDIA_TYPE_MUSIC,
    speed = 1.0f,
  )

  /**
   * Records every call in order, with its argument. Order matters as much as the value: `prepare`
   * before `setMediaItems`, or `seekTo` before the finger lifts, are the shape of bug a
   * set-of-calls assertion cannot see.
   */
  private class FakePlaybackControls : PlaybackControls {
    val calls = mutableListOf<String>()

    private val published = MutableStateFlow(PlaybackState.NOTHING_PLAYING)
    override val state: StateFlow<PlaybackState> = published
    override val queue = MutableStateFlow(QueueSnapshot.EMPTY)
    override val skipLengths = MutableStateFlow(SkipLengths())

    fun publish(playback: PlaybackState) {
      published.value = playback
    }

    /**
     * What the **player** answers right now, kept deliberately independent of [state]'s last
     * published snapshot so a test can set the two to disagree — see
     * `play pause asks the player what it is doing, not the last sampled snapshot`.
     */
    var playerIsPlaying = false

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

    override suspend fun next() {
      calls += "next"
    }

    override suspend fun previous() {
      calls += "previous"
    }

    var playerPositionMs = 0L

    override suspend fun positionMs(): Long = playerPositionMs

    override suspend fun seekTo(index: Int, positionMs: Long) {
      calls += "seekTo($index, $positionMs)"
    }

    override suspend fun seekTo(positionMs: Long) {
      calls += "seekTo($positionMs)"
    }

    override suspend fun retry() {
      calls += "retry"
    }

    override suspend fun setRepeat(repeat: Repeat) {
      calls += "setRepeat($repeat)"
    }

    override suspend fun drop(mediaId: String) {
      calls += "drop($mediaId)"
    }
  }

  private val dispatcher = StandardTestDispatcher()

  @BeforeEach
  fun setUp() = Dispatchers.setMain(dispatcher)

  @AfterEach
  fun tearDown() = Dispatchers.resetMain()

  /**
   * [PlayerViewModel.uiState] is a `combine(...).stateIn(WhileSubscribed(..))`, so it produces
   * nothing at all without an active collector — the same reason `:feature:library`'s view-model
   * tests have a `warm` of their own.
   */
  private fun TestScope.warm(
    controls: FakePlaybackControls,
    ratings: FakeRatings = FakeRatings(),
    sleepTimer: FakeSleepTimer = FakeSleepTimer(),
  ): PlayerViewModel {
    val viewModel = PlayerViewModel(controls, ratings, sleepTimer)
    backgroundScope.launch { viewModel.uiState.collect {} }
    return viewModel
  }

  /**
   * A [Ratings] that keeps its ratings in memory, the way the server plus the mirror do together.
   *
   * `MutableStateFlow` per song rather than a plain map, because [PlayerViewModel] subscribes to
   * the flow for whatever is playing and re-subscribes on a track change -- a fake that returned a
   * `flowOf(..)` snapshot would make every one of those tests pass without the subscription
   * existing at all.
   */
  private class FakeRatings : Ratings {
    val ratings = mutableMapOf<String, MutableStateFlow<SongRating>>()
    val tapped = mutableListOf<Pair<String, SongRating>>()

    /** Non-null makes every [rate] fail, the way a refused write or a dead network does. */
    var failWith: Throwable? = null

    /** The same, once the rating itself is saved: the playlist edit after it is what failed. */
    var failAfterSaving: Throwable? = null

    override fun ratingOf(songId: String): StateFlow<SongRating> = flowFor(songId)

    override suspend fun rate(songId: String, tapped: SongRating): SongRating {
      this.tapped += songId to tapped
      failWith?.let { throw it }
      val next = flowFor(songId).value.toggledTo(tapped)
      flowFor(songId).value = next
      failAfterSaving?.let { throw it }
      return next
    }

    private fun flowFor(songId: String) =
      ratings.getOrPut(songId) { MutableStateFlow(SongRating.Neutral) }
  }

  private class FakeSleepTimer : SleepTimer {
    override val state = MutableStateFlow<SleepTimerState>(SleepTimerState.Off)
    val calls = mutableListOf<Any>()

    override fun start(request: SleepTimerRequest) {
      calls += request
    }

    override fun extend() {
      calls += "extend"
    }

    override fun cancel() {
      calls += "cancel"
    }
  }

  private fun PlayerViewModel.content(): PlayerUiState.Content =
    uiState.value as PlayerUiState.Content

  @Test
  fun `before anything has played the screen says nothing is playing`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val viewModel = warm(controls)
    advanceUntilIdle()

    assertThat(viewModel.uiState.value).isEqualTo(PlayerUiState.NothingPlaying)
  }

  /**
   * Connecting is what starts the state flowing at all. Without it the screen renders
   * `NothingPlaying` forever while audio is audibly playing — a bug with no test to fail, since
   * every other assertion in this class publishes state through the fake directly.
   */
  @Test
  fun `constructing the view model connects to the session`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    warm(controls)
    advanceUntilIdle()

    assertThat(controls.calls).containsExactly("connect")
  }

  @Test
  fun `the screen renders whatever the connection reports, whole`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val viewModel = warm(controls)

    controls.publish(playing)
    advanceUntilIdle()
    // The whole value, so no field can be dropped, defaulted or swapped on the way through.
    assertThat(viewModel.content().playback).isEqualTo(playing)

    // A second, disjoint observation: a `uiState` wired to a constant, or one that latched onto
    // the first state it saw, passes the assertion above and fails this one.
    val second = playing.copy(mediaId = "song-2", title = "Track 2", positionMs = 9_000L)
    controls.publish(second)
    advanceUntilIdle()
    assertThat(viewModel.content().playback).isEqualTo(second)
  }

  @Test
  fun `play pause pauses a playing player`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val viewModel = warm(controls)
    controls.playerIsPlaying = true
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.playPause()
    advanceUntilIdle()

    // `containsExactly`, not `contains`: an implementation that called both would satisfy a
    // `contains("pause")` while making the button do nothing visible.
    assertThat(controls.calls).containsExactly("isPlaying", "pause")
  }

  @Test
  fun `play pause plays a paused player`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val viewModel = warm(controls)
    controls.playerIsPlaying = false
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.playPause()
    advanceUntilIdle()

    assertThat(controls.calls).containsExactly("isPlaying", "play")
  }

  /**
   * The decision reads the **player**, not [PlaybackState.isPlaying] from the last published
   * snapshot. `PlaybackConnection` samples the position on a 250 ms ticker, so a second tap
   * arriving inside that window against a stale snapshot toggles the wrong way — the classic
   * "pause, then tap again, and it pauses again" bug.
   *
   * The two are set to disagree here, so an implementation reading `state.value.isPlaying` fails.
   */
  @Test
  fun `play pause asks the player what it is doing, not the last sampled snapshot`() =
    runTest(dispatcher) {
      val controls = FakePlaybackControls()
      val viewModel = warm(controls)
      // The snapshot still says "playing"; the player has already stopped.
      controls.publish(playing.copy(isPlaying = true))
      controls.playerIsPlaying = false
      advanceUntilIdle()
      controls.calls.clear()

      viewModel.playPause()
      advanceUntilIdle()

      assertThat(controls.calls).containsExactly("isPlaying", "play")
    }

  @Test
  fun `a tap on repeat asks for the mode after the one the player is in`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val viewModel = warm(controls)
    advanceUntilIdle()
    controls.calls.clear()

    for (now in Repeat.entries) {
      controls.publish(playing.copy(repeat = now))
      viewModel.cycleRepeat()
      advanceUntilIdle()
    }

    assertThat(controls.calls).containsExactly("setRepeat(ALL)", "setRepeat(ONE)", "setRepeat(OFF)")
  }

  @Test
  fun `a tap on repeat does nothing where the player cannot repeat`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val viewModel = warm(controls)
    controls.publish(playing.copy(repeat = null))
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.cycleRepeat()
    advanceUntilIdle()

    assertThat(controls.calls).isEmpty()
  }

  /**
   * Next and previous, each asserted to call *its own* transport method and not the other's. A
   * pair of one-line delegating methods is exactly where a copy-paste swap survives every
   * coverage gate: both run, both are 100% covered, and the buttons walk the queue backwards.
   */
  @Test
  fun `next and previous each ask for their own direction`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val viewModel = warm(controls)
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.next()
    advanceUntilIdle()
    assertThat(controls.calls).containsExactly("next")

    controls.calls.clear()
    viewModel.previous()
    advanceUntilIdle()
    assertThat(controls.calls).containsExactly("previous")
  }

  @Test
  fun `scrubbing moves the thumb and does not touch the player`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val viewModel = warm(controls)
    controls.publish(playing)
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.scrubTo(4_500L)
    advanceUntilIdle()

    assertThat(viewModel.content().displayPositionMs).isEqualTo(4_500L)
    assertThat(viewModel.content().isScrubbing).isTrue
    // Seeking on every drag pixel is what makes a seek bar stutter and the audio chatter.
    assertThat(controls.calls).isEmpty()
  }

  /**
   * A position tick arriving mid-drag must not move the thumb. This is the bug the whole
   * `displayPositionMs`/`isScrubbing` pair exists to prevent, and it is invisible in a screenshot:
   * on a device the thumb springs back to the playhead every 250 ms and the bar cannot be used.
   */
  @Test
  fun `a position tick during a drag does not move the thumb`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val viewModel = warm(controls)
    controls.publish(playing)
    advanceUntilIdle()

    viewModel.scrubTo(4_500L)
    advanceUntilIdle()
    controls.publish(playing.copy(positionMs = 2_250L))
    advanceUntilIdle()

    assertThat(viewModel.content().displayPositionMs).isEqualTo(4_500L)
    // ...while the truth underneath is still the player's own, so releasing has something honest
    // to fall back to.
    assertThat(viewModel.content().playback.positionMs).isEqualTo(2_250L)
  }

  @Test
  fun `committing a scrub seeks to where the finger stopped`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val viewModel = warm(controls)
    controls.publish(playing)
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.scrubTo(4_500L)
    viewModel.commitScrub()
    advanceUntilIdle()
    assertThat(controls.calls).containsExactly("seekTo(4500)")

    // Two disjoint observations of the seek target: a `seekTo(4_500L)` constant, or a `seekTo` fed
    // from `playback.positionMs` instead of from the scrub, passes the first and fails this.
    controls.calls.clear()
    viewModel.scrubTo(1_200L)
    viewModel.commitScrub()
    advanceUntilIdle()
    assertThat(controls.calls).containsExactly("seekTo(1200)")
  }

  @Test
  fun `committing a scrub hands the thumb back to the player`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val viewModel = warm(controls)
    controls.publish(playing)
    advanceUntilIdle()

    viewModel.scrubTo(4_500L)
    viewModel.commitScrub()
    advanceUntilIdle()

    assertThat(viewModel.content().isScrubbing).isFalse
    // Back on the player's own position -- not left frozen at 4_500 until the next tick, which
    // would render as a bar that jumps twice for one drag.
    assertThat(viewModel.content().displayPositionMs).isEqualTo(2_000L)
  }

  /**
   * `Slider`'s `onValueChangeFinished` fires on a plain tap as well as on a drag, and a tap that
   * moved nothing must not seek. Without the early return this seeks to whatever the previous
   * drag left behind — or, worse, to 0.
   */
  @Test
  fun `committing without a scrub touches nothing`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val viewModel = warm(controls)
    controls.publish(playing)
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.commitScrub()
    advanceUntilIdle()

    assertThat(controls.calls).isEmpty()
    assertThat(viewModel.content().isScrubbing).isFalse
  }

  /**
   * A `Slider` whose range starts at 0 cannot produce a negative, but a float-to-long conversion
   * of a value a hair under zero can, and `MediaController.seekTo` with a negative is undefined.
   */
  @Test
  fun `a scrub before the start of the track is clamped to zero`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val viewModel = warm(controls)
    controls.publish(playing)
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.scrubTo(-40L)
    viewModel.commitScrub()
    advanceUntilIdle()

    assertThat(controls.calls).containsExactly("seekTo(0)")
  }

  /**
   * **The transport button on a failed player retries.**
   *
   * `play()` on a player Media3 has moved to `STATE_IDLE` sets `playWhenReady` and returns; nothing
   * plays, no error is raised, and the user is left tapping a button that does nothing. The old
   * body called exactly that.
   *
   * Note what is asserted: `containsExactly("retry")` and not `contains`. The player is never
   * asked what it is doing -- `isPlaying` would be a round trip to a player whose answer cannot
   * change the decision -- and `play` must not be called after `retry`, because `retry` already
   * ends in one.
   */
  @Test
  fun `play on a failed player re-prepares it rather than doing nothing`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val viewModel = warm(controls)
    controls.publish(playing.copy(isPlaying = false, failure = PlaybackFailure.Connection))
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.playPause()
    advanceUntilIdle()

    assertThat(controls.calls).containsExactly("retry")
  }

  /**
   * The other half of the same conjunction. Without this, deleting the `failure != null` guard --
   * i.e. always retrying -- leaves the test above green.
   */
  @Test
  fun `play on a healthy paused player still plays rather than re-preparing`() =
    runTest(dispatcher) {
      val controls = FakePlaybackControls()
      val viewModel = warm(controls)
      controls.publish(playing.copy(isPlaying = false))
      controls.playerIsPlaying = false
      advanceUntilIdle()
      controls.calls.clear()

      viewModel.playPause()
      advanceUntilIdle()

      assertThat(controls.calls).containsExactly("isPlaying", "play")
    }

  /** The error message's own button, which is the same call by a different route. */
  @Test
  fun `the retry action re-prepares the player`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val viewModel = warm(controls)
    controls.publish(playing.copy(isPlaying = false, failure = PlaybackFailure.Server))
    advanceUntilIdle()
    controls.calls.clear()

    viewModel.retry()
    advanceUntilIdle()

    assertThat(controls.calls).containsExactly("retry")
  }

  /**
   * A failure reaches the screen at all. `PlayerUiState.Content` carries the whole `PlaybackState`,
   * so this would pass by construction -- except that it also pins the discriminator: a failed
   * track keeps its `mediaId`, so the screen renders `Content` and not `NothingPlaying`, which is
   * the only state that could show an error.
   */
  @Test
  fun `a failed track is still content, so the error has somewhere to render`() =
    runTest(dispatcher) {
      val controls = FakePlaybackControls()
      val viewModel = warm(controls)
      controls.publish(playing.copy(isPlaying = false, failure = PlaybackFailure.Unplayable))
      advanceUntilIdle()

      assertThat(viewModel.content().playback.failure).isEqualTo(PlaybackFailure.Unplayable)
    }

  // ---- The thumbs ----

  @Test
  fun `the thumb on the playing track comes from the rating source`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val ratings = FakeRatings()
    ratings.ratings["song-1"] = MutableStateFlow(SongRating.Promoted)
    val viewModel = warm(controls, ratings)

    controls.publish(playing)
    advanceUntilIdle()

    assertThat(viewModel.content().rating).isEqualTo(SongRating.Promoted)
  }

  @Test
  fun `a rating written elsewhere reaches the screen without a track change`() = runTest(dispatcher) {
    // The subscription, not a snapshot. Rating a track from another surface -- or the reconcile
    // bringing one down from the server -- has to light the thumb on a screen that is already open,
    // and a `ratingOf` collected once at construction would never see it.
    val controls = FakePlaybackControls()
    val ratings = FakeRatings()
    val viewModel = warm(controls, ratings)
    controls.publish(playing)
    advanceUntilIdle()

    ratings.ratings.getValue("song-1").value = SongRating.Demoted
    advanceUntilIdle()

    assertThat(viewModel.content().rating).isEqualTo(SongRating.Demoted)
  }

  @Test
  fun `the thumb follows the track rather than staying on the one it was tapped for`() =
    runTest(dispatcher) {
      val controls = FakePlaybackControls()
      val ratings = FakeRatings()
      ratings.ratings["song-1"] = MutableStateFlow(SongRating.Promoted)
      ratings.ratings["song-2"] = MutableStateFlow(SongRating.Demoted)
      val viewModel = warm(controls, ratings)
      controls.publish(playing)
      advanceUntilIdle()

      controls.publish(playing.copy(mediaId = "song-2", title = "Track 2"))
      advanceUntilIdle()

      assertThat(viewModel.content().rating).isEqualTo(SongRating.Demoted)
    }

  @Test
  fun `a tap rates the track that is playing`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val ratings = FakeRatings()
    val viewModel = warm(controls, ratings)
    controls.publish(playing)
    advanceUntilIdle()

    viewModel.thumb(SongRating.Promoted)
    advanceUntilIdle()

    assertThat(ratings.tapped).containsExactly("song-1" to SongRating.Promoted)
    assertThat(viewModel.content().rating).isEqualTo(SongRating.Promoted)
  }

  @Test
  fun `a thumbs down takes the track out of the queue at once`() = runTest(dispatcher) {
    // The owner's words: "the thumbs down should immediately remove the song from the playlist".
    // A demoted song is one they do not want to hear; leaving it playing until it ends is the
    // opposite of what the tap asked for.
    val controls = FakePlaybackControls()
    val viewModel = warm(controls, FakeRatings())
    controls.publish(playing)
    advanceUntilIdle()

    viewModel.thumb(SongRating.Demoted)
    advanceUntilIdle()

    assertThat(controls.calls).contains("drop(song-1)")
  }

  @Test
  fun `taking a thumbs down back does not remove anything`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val ratings = FakeRatings().apply { ratings["song-1"] = MutableStateFlow(SongRating.Demoted) }
    val viewModel = warm(controls, ratings)
    controls.publish(playing)
    advanceUntilIdle()

    viewModel.thumb(SongRating.Demoted) // toggles Demoted -> Neutral
    advanceUntilIdle()

    assertThat(controls.calls.filter { it.startsWith("drop") }).isEmpty()
  }

  @Test
  fun `a thumbs up keeps the track playing`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val viewModel = warm(controls, FakeRatings())
    controls.publish(playing)
    advanceUntilIdle()

    viewModel.thumb(SongRating.Promoted)
    advanceUntilIdle()

    assertThat(controls.calls.filter { it.startsWith("drop") }).isEmpty()
  }

  @Test
  fun `a thumbs down the server refused leaves the queue alone`() = runTest(dispatcher) {
    // The rating did not land, so the song is not demoted anywhere; dropping it would be a
    // removal the listener cannot see a reason for.
    val controls = FakePlaybackControls()
    val ratings = FakeRatings().apply { failWith = java.io.IOException("the server refused") }
    val viewModel = warm(controls, ratings)
    controls.publish(playing)
    advanceUntilIdle()

    viewModel.thumb(SongRating.Demoted)
    advanceUntilIdle()

    assertThat(controls.calls.filter { it.startsWith("drop") }).isEmpty()
  }

  @Test
  fun `a thumbs down that was saved takes the track out though the playlist failed`() = runTest(dispatcher) {
    // Tapping again would have been the way to clear it, so there was none to get rid of the song.
    val controls = FakePlaybackControls()
    val ratings = FakeRatings().apply { failAfterSaving = java.io.IOException("no answer") }
    val viewModel = warm(controls, ratings)
    controls.publish(playing)
    advanceUntilIdle()

    viewModel.thumb(SongRating.Demoted)
    advanceUntilIdle()

    assertThat(controls.calls).contains("drop(song-1)")
    assertThat(viewModel.content().ratingFailed).isTrue()
  }

  @Test
  fun `a thumbs down that could not be taken back leaves the queue alone`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val ratings = FakeRatings().apply {
      ratings["song-1"] = MutableStateFlow(SongRating.Demoted)
      failWith = java.io.IOException("the server refused")
    }
    val viewModel = warm(controls, ratings)
    controls.publish(playing)
    advanceUntilIdle()

    viewModel.thumb(SongRating.Demoted)
    advanceUntilIdle()

    assertThat(controls.calls.filter { it.startsWith("drop") }).isEmpty()
  }

  @Test
  fun `a tap with nothing playing rates nothing rather than throwing`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val ratings = FakeRatings()
    val viewModel = warm(controls, ratings)
    advanceUntilIdle()

    viewModel.thumb(SongRating.Promoted)
    advanceUntilIdle()

    assertThat(ratings.tapped).isEmpty()
    assertThat(viewModel.uiState.value).isEqualTo(PlayerUiState.NothingPlaying)
  }

  @Test
  fun `a refused rating is reported on the screen rather than swallowed`() = runTest(dispatcher) {
    // A failed write leaves the mirror untouched, so the thumb does not light -- which on its own
    // is indistinguishable from a tap that missed the button. The flag is what tells them apart.
    val controls = FakePlaybackControls()
    val ratings = FakeRatings()
    ratings.failWith = java.io.IOException("the server refused")
    val viewModel = warm(controls, ratings)
    controls.publish(playing)
    advanceUntilIdle()

    viewModel.thumb(SongRating.Promoted)
    advanceUntilIdle()

    assertThat(viewModel.content().ratingFailed).isTrue
    assertThat(viewModel.content().rating).isEqualTo(SongRating.Neutral)
  }

  @Test
  fun `a refused rating is not blamed on the next track`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val ratings = FakeRatings()
    ratings.failWith = java.io.IOException("the server refused")
    val viewModel = warm(controls, ratings)
    controls.publish(playing)
    advanceUntilIdle()
    viewModel.thumb(SongRating.Promoted)
    advanceUntilIdle()
    assertThat(viewModel.content().ratingFailed).isTrue

    controls.publish(playing.copy(mediaId = "song-2"))
    advanceUntilIdle()

    assertThat(viewModel.content().ratingFailed).isFalse
  }

  @Test
  fun `a rating that succeeds after one that failed clears the message`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val ratings = FakeRatings()
    ratings.failWith = java.io.IOException("the server refused")
    val viewModel = warm(controls, ratings)
    controls.publish(playing)
    advanceUntilIdle()
    viewModel.thumb(SongRating.Promoted)
    advanceUntilIdle()

    ratings.failWith = null
    viewModel.thumb(SongRating.Promoted)
    advanceUntilIdle()

    assertThat(viewModel.content().ratingFailed).isFalse
    assertThat(viewModel.content().rating).isEqualTo(SongRating.Promoted)
  }

  // ---- the sleep timer --------------------------------------------------------------------------

  @Test
  fun `the screen shows the sleep timer as it runs down`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val timer = FakeSleepTimer()
    val viewModel = warm(controls, sleepTimer = timer)
    controls.publish(playing)
    advanceUntilIdle()
    assertThat(viewModel.content().sleepTimer).isEqualTo(SleepTimerState.Off)

    val running = SleepTimerState.Running(remainingMs = 60_000L, untilEndOfChapter = false, isFading = false)
    timer.state.value = running
    advanceUntilIdle()
    assertThat(viewModel.content().sleepTimer).isEqualTo(running)
  }

  @Test
  fun `each choice of the menu does its own thing to the timer`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val timer = FakeSleepTimer()
    val viewModel = warm(controls, sleepTimer = timer)
    controls.publish(playing)
    controls.queue.value = QueueSnapshot(
      listOf(QueueItem("song-1", "A", null, 5_000L), QueueItem("song-2", "B", null, 9_000L)),
      currentIndex = 0,
    )
    advanceUntilIdle()

    viewModel.onSleepTimer(SleepTimerChoice.After(600_000L))
    viewModel.onSleepTimer(SleepTimerChoice.EndOfSong)
    viewModel.onSleepTimer(SleepTimerChoice.More)
    viewModel.onSleepTimer(SleepTimerChoice.Off)

    assertThat(timer.calls).containsExactly(
      SleepTimerRequest.Duration(600_000L),
      SleepTimerRequest.UntilPosition(
        "song-1", 4_500L, listOf(StopMark("song-1", 4_500L), StopMark("song-2", 8_500L)),
      ),
      "extend",
      "cancel",
    )
  }

  @Test
  fun `the end of a song nobody knows the length of starts nothing`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val timer = FakeSleepTimer()
    val viewModel = warm(controls, sleepTimer = timer)
    controls.publish(playing.copy(durationMs = 0L))
    advanceUntilIdle()

    viewModel.onSleepTimer(SleepTimerChoice.EndOfSong)

    assertThat(timer.calls).isEmpty()
  }

  // ---- back in a book ---------------------------------------------------------------------------

  private val book = QueueSnapshot(
    listOf(
      QueueItem("part-1", "Part 1", null, 60_000L, isBook = true),
      QueueItem("part-2", "Part 2", null, 60_000L, isBook = true),
    ),
    currentIndex = 1,
  )

  @Test
  fun `the skip back is as long as the listener set it`() = runTest(dispatcher) {
    val controls = FakePlaybackControls()
    val viewModel = warm(controls)
    controls.publish(playing)
    controls.queue.value = book
    advanceUntilIdle()
    assertThat(viewModel.content().skipBackSeconds).isEqualTo(30)

    controls.skipLengths.value = SkipLengths(backSeconds = 10)
    advanceUntilIdle()
    assertThat(viewModel.content().skipBackSeconds).isEqualTo(10)

    // From where the player is, and not from the last picture of it.
    controls.playerPositionMs = 45_000L
    controls.calls.clear()
    viewModel.skipBack()
    advanceUntilIdle()
    assertThat(controls.calls).containsExactly("seekTo(1, 35000)")
  }

  @Test
  fun `a skip back near the start of a part ends in the part before it`() {
    assertThat(book.back(from = 30_000L, by = 30_000L)).isEqualTo(1 to 0L)
    assertThat(book.back(from = 10_000L, by = 30_000L)).isEqualTo(0 to 40_000L)
    // A part shorter than the skip is not skipped as a whole.
    val short = book.copy(items = book.items.map { it.copy(durationMs = 5_000L) })
    assertThat(short.back(from = 1_000L, by = 30_000L)).isEqualTo(0 to 0L)
  }

  @Test
  fun `a skip back stops at the start where nothing is known of what came before`() {
    assertThat(book.copy(currentIndex = 0).back(from = 10_000L, by = 30_000L)).isEqualTo(0 to 0L)
    val unknown = book.copy(items = book.items.map { it.copy(durationMs = 0L) })
    assertThat(unknown.back(from = 10_000L, by = 30_000L)).isEqualTo(1 to 0L)
  }
}
