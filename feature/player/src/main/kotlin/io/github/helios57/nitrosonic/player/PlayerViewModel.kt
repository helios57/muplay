package io.github.helios57.nitrosonic.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.helios57.nitrosonic.database.ListeningSettings
import io.github.helios57.nitrosonic.media.PlaybackConnection
import io.github.helios57.nitrosonic.media.PlaybackState
import io.github.helios57.nitrosonic.media.QueueSnapshot
import io.github.helios57.nitrosonic.media.Repeat
import io.github.helios57.nitrosonic.media.isPlayingOrLoading
import io.github.helios57.nitrosonic.model.SkipLengths
import io.github.helios57.nitrosonic.model.SleepTimerRequest
import io.github.helios57.nitrosonic.model.SleepTimerState
import io.github.helios57.nitrosonic.model.SongRating
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The playback operations [PlayerViewModel] needs, abstracted for the same reason
 * `:feature:library`'s `LibrarySource` is: [PlaybackConnection] is a concrete,
 * `@Inject`-constructed class that binds a `MediaController` to the main `Looper`, so it cannot be
 * subclassed into a hand-written fake, and constructing the real one needs a device and a running
 * media session. This project bans mock frameworks (`ConventionTest`), so this interface is the
 * only way [PlayerViewModel]'s own decisions can be proved anywhere but on an emulator. Real usage
 * is bound to [PlaybackConnection] by the `@Inject` secondary constructor below.
 *
 * **Primitives, not intentions.** [play], [pause] and [isPlaying] are three members rather than one
 * `playPause()`, and [seekTo] takes the target rather than the view model handing over a "commit
 * the scrub" instruction. A coarser seam would move the decisions this view model exists to make
 * down into the adapter, where no test can reach them — the "verified at a different layer from
 * where it is applied" defect this project records by name.
 */
interface PlaybackControls {

  /** The live playback snapshot, as `PlaybackConnection` publishes it. */
  val state: StateFlow<PlaybackState>

  /** What is queued around it. */
  val queue: StateFlow<QueueSnapshot>

  /** How far the skip buttons go in a book, as the listener set it. */
  val skipLengths: Flow<SkipLengths>

  /** Connects to the session if it is not connected yet. Idempotent. */
  suspend fun connect()

  /**
   * What the **player** is doing right now, which is not always what [state] last published:
   * `PlaybackConnection` samples on a 250 ms ticker, and a second tap arriving inside that window
   * against a stale snapshot toggles the wrong way.
   */
  suspend fun isPlaying(): Boolean

  suspend fun play()

  suspend fun pause()

  suspend fun next()

  suspend fun previous()

  suspend fun seekTo(positionMs: Long)

  /** Where the **player** is right now; see [isPlaying]. */
  suspend fun positionMs(): Long

  /** To [positionMs] in the item at [index] of the queue. */
  suspend fun seekTo(index: Int, positionMs: Long)

  /**
   * Re-prepares the player after a failure, and starts it again.
   *
   * A member of its own rather than something [play] does when it notices an error, because a
   * player Media3 has moved to `STATE_IDLE` **ignores `play()` entirely** -- it sets
   * `playWhenReady` and returns, and nothing happens, forever. That silence is the second half of
   * the defect [io.github.helios57.nitrosonic.media.PlaybackFailure] describes: the error was invisible, and the one
   * control a user would reach for did nothing.
   */
  suspend fun retry()

  suspend fun setRepeat(repeat: Repeat)

  /**
   * Takes the item with [mediaId] out of the queue if it is still the current one, and carries on
   * with the next. Keyed by id rather than "whatever is current" because the rating that asks for
   * it is a network round trip, and the track may have changed by the time it answers.
   */
  suspend fun drop(mediaId: String) {}
}

/**
 * Drives both the full player screen and the mini player, from one shared [PlaybackConnection].
 *
 * One view model for both surfaces on purpose: two would mean two subscriptions to the same
 * controller and two chances for them to disagree about what is playing, which a user sees as a
 * mini player showing one track while the screen behind it shows another.
 *
 * Every rule about *what the screen shows* lives in [playerUiState], which is pure and unit-tested
 * on the fast tier; this class combines flows, holds the scrub position, and runs the transport
 * actions.
 */
@HiltViewModel
class PlayerViewModel(
  private val controls: PlaybackControls,
  private val ratings: Ratings,
  private val sleepTimer: SleepTimer,
) : ViewModel() {

  @Inject
  constructor(
    connection: PlaybackConnection,
    ratings: Ratings.Impl,
    sleepTimer: SleepTimer.Impl,
    settings: ListeningSettings,
  ) : this(
    ratings = ratings,
    sleepTimer = sleepTimer,
    controls =
    object : PlaybackControls {
      override val state: StateFlow<PlaybackState> = connection.state

      override val queue: StateFlow<QueueSnapshot> = connection.queue

      override val skipLengths: Flow<SkipLengths> = settings.skipLengths

      override suspend fun connect() {
        connection.controller()
      }

      override suspend fun isPlaying(): Boolean = connection.controller().isPlayingOrLoading()

      override suspend fun play() = connection.controller().play()

      override suspend fun pause() = connection.controller().pause()

      override suspend fun next() = connection.controller().seekToNextMediaItem()

      override suspend fun previous() = connection.controller().seekToPreviousMediaItem()

      override suspend fun seekTo(positionMs: Long) = connection.controller().seekTo(positionMs)

      override suspend fun positionMs(): Long = connection.controller().currentPosition

      override suspend fun seekTo(index: Int, positionMs: Long) =
        connection.controller().seekTo(index, positionMs)

      // `prepare()` then `play()`, and the first of the two is belt-and-braces rather than the
      // load-bearing half -- measured, because an earlier version of this comment guessed the
      // other way. A `MediaController.play()` does not reach the player directly: it becomes
      // `MediaSessionImpl.handleMediaControllerPlayRequest`, which calls
      // `Util.handlePlayButtonAction`, which prepares an `STATE_IDLE` player *itself* before
      // playing. (Read out of `media3-common-1.11.0`'s bytecode; and `PlaybackJourneyTest`'s retry
      // journey stays green with this line deleted, which is the same fact from the other side.)
      //
      // It stays because it is what this method *means*. `PlaybackControls` is an interface whose
      // other implementations are hand-built, and "restart a player that failed" should not be
      // spelled `play()` and left to depend on a courtesy inside somebody else's session.
      override suspend fun drop(mediaId: String) {
        val controller = connection.controller()
        val index = controller.currentMediaItemIndex
        if (controller.currentMediaItem?.mediaId == mediaId) controller.removeMediaItem(index)
      }

      override suspend fun retry() {
        val controller = connection.controller()
        controller.prepare()
        controller.play()
      }

      override suspend fun setRepeat(repeat: Repeat) {
        connection.controller().repeatMode = repeat.mode
      }
    },
  )

  /** Non-null only while a finger is on the seek bar. See [PlayerUiState.Content]. */
  private val scrubPositionMs = MutableStateFlow<Long?>(null)

  /**
   * The track whose thumb tap did not reach the server; see [PlayerUiState.Content.ratingFailed].
   * Its id and not a flag, or the message would stay up under the track that follows.
   */
  private val ratingFailedFor = MutableStateFlow<String?>(null)

  /**
   * The thumb on whatever is playing, re-subscribed when the track changes.
   *
   * `distinctUntilChanged` on the **media id**, not on the whole state: `controls.state` ticks
   * about four times a second with a new position, and without it every tick would tear down the
   * database query and start it again.
   */
  @OptIn(ExperimentalCoroutinesApi::class)
  private val rating: StateFlow<SongRating> =
    controls.state
      .map { it.mediaId }
      .distinctUntilChanged()
      .flatMapLatest { mediaId ->
        if (mediaId == null) flowOf(SongRating.Neutral) else ratings.ratingOf(mediaId)
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = SongRating.Neutral,
      )

  /** What stands on the screen beside the playback itself. In one, because `combine` takes five. */
  private data class Beside(
    val rating: SongRating,
    val ratingFailedFor: String?,
    val sleepTimer: SleepTimerState,
    val skipLengths: SkipLengths,
  )

  val uiState: StateFlow<PlayerUiState> =
    combine(
      controls.state,
      scrubPositionMs,
      combine(rating, ratingFailedFor, sleepTimer.state, controls.skipLengths, ::Beside),
    ) { playback, scrub, beside ->
      playerUiState(
        playback,
        scrub,
        beside.rating,
        ratingFailed = beside.ratingFailedFor != null && beside.ratingFailedFor == playback.mediaId,
        sleepTimer = beside.sleepTimer,
        skipBackSeconds = beside.skipLengths.backSeconds,
      )
    }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = PlayerUiState.NothingPlaying,
      )

  init {
    // Connecting is what starts the state flowing at all; without it the screen renders
    // NothingPlaying forever while audio is audibly playing.
    viewModelScope.launch { controls.connect() }
  }

  /**
   * The transport button, and **after a failure it retries rather than doing nothing**.
   *
   * Read from `controls.state` rather than asked of the player, unlike [PlaybackControls.isPlaying]
   * one line below: `playerError` is state Media3 holds until `prepare()` clears it, so the 250 ms
   * snapshot cannot be stale about it in the way `isPlaying` can.
   */
  fun playPause() {
    viewModelScope.launch {
      when {
        controls.state.value.failure != null -> controls.retry()
        controls.isPlaying() -> controls.pause()
        else -> controls.play()
      }
    }
  }

  /** The error message's own action. Same call as a play tap on a failed player; see [playPause]. */
  fun retry() {
    viewModelScope.launch { controls.retry() }
  }

  fun next() {
    viewModelScope.launch { controls.next() }
  }

  fun previous() {
    viewModelScope.launch { controls.previous() }
  }

  /** The skip back of a book, by the listener's own length. */
  fun skipBack() {
    viewModelScope.launch {
      val (index, positionMs) =
        controls.queue.value.back(from = controls.positionMs(), by = controls.skipLengths.first().backMs)
      controls.seekTo(index, positionMs)
    }
  }

  /** A choice from the sleep timer's menu. Not launched: the timer wants the main thread, and has it. */
  internal fun onSleepTimer(choice: SleepTimerChoice) = when (choice) {
    is SleepTimerChoice.After -> sleepTimer.start(SleepTimerRequest.Duration(choice.millis))
    SleepTimerChoice.EndOfSong ->
      endOfSong(controls.state.value, controls.queue.value)?.let(sleepTimer::start) ?: Unit
    SleepTimerChoice.More -> sleepTimer.extend()
    SleepTimerChoice.Off -> sleepTimer.cancel()
  }

  /** Off, the queue, this track, off. Nothing where the player cannot repeat. */
  fun cycleRepeat() {
    val current = controls.state.value.repeat ?: return
    viewModelScope.launch { controls.setRepeat(current.next()) }
  }

  /** Called on every drag. Moves the thumb only; the player is not touched until [commitScrub]. */
  fun scrubTo(positionMs: Long) {
    scrubPositionMs.value = positionMs.coerceAtLeast(0L)
  }

  /**
   * Called when the finger lifts.
   *
   * The early return is load-bearing rather than defensive: `Slider`'s `onValueChangeFinished`
   * fires for a plain tap that moved nothing as well as for a drag, and without it that tap would
   * seek to whatever the previous drag left behind.
   */
  fun commitScrub() {
    val target = scrubPositionMs.value ?: return
    viewModelScope.launch {
      controls.seekTo(target)
      scrubPositionMs.value = null
    }
  }

  /**
   * A thumb tap on whatever is playing.
   *
   * The media id is read at the moment the tap is handled and passed down, so a track change
   * mid-request cannot redirect the rating onto the song that followed. A failure sets
   * [PlayerUiState.Content.ratingFailed] rather than throwing: the write is the listener's, not the
   * app's, and a crash is not a reasonable answer to a server that said no.
   *
   * **From `controls.state`, not from [uiState].** The two carry the same id, and routing through
   * the UI type was the first version of this line -- `(uiState.value as? Content)?.playback?.mediaId`
   * -- which reads fine and is worse in two ways. [uiState] is `WhileSubscribed`, so it can be a
   * five-second-old `NothingPlaying` while audio is playing; and `Content` exists only where
   * `playback.mediaId` is non-null, so two of that chain's four null checks were unreachable, which
   * is a branch counter nothing can ever move (CLAUDE.md records the shape).
   */
  fun thumb(tapped: SongRating) {
    val mediaId = controls.state.value.mediaId ?: return
    viewModelScope.launch {
      val before = ratings.ratingOf(mediaId).first()
      val outcome = runCatching { ratings.rate(mediaId, tapped) }
      ratingFailedFor.value = mediaId.takeIf { outcome.isFailure }
      // A demoted song is one the listener does not want to hear: out of the queue now, not when
      // it ends. Only once the rating has landed, and only on the way *to* Demoted. Read back
      // rather than taken from the outcome: the rating can have landed and only the playlist edit
      // after it have failed.
      val after = ratings.ratingOf(mediaId).first()
      if (after == SongRating.Demoted && before != after) controls.drop(mediaId)
    }
  }

  private companion object {
    const val STOP_TIMEOUT_MILLIS = 5_000L
  }
}

/**
 * Where [by] before [from] is: which item, and where in it.
 *
 * A book is often one file to a chapter, so a skip back just after a chapter began ends in the one
 * before. `BookTimeline.offset` does the same for the book's own player, which knows the book.
 */
internal fun QueueSnapshot.back(from: Long, by: Long): Pair<Int, Long> {
  val before = items.getOrNull(currentIndex - 1)?.durationMs ?: 0L
  return if (from >= by || before <= 0L) {
    currentIndex to (from - by).coerceAtLeast(0L)
  } else {
    currentIndex - 1 to (before + from - by).coerceAtLeast(0L)
  }
}
