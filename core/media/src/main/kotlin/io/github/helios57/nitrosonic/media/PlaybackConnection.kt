package io.github.helios57.nitrosonic.media

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.Job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * The one bridge between the playback service and everything that renders it.
 *
 * `:feature:player` gets a [PlaybackState] `StateFlow` and a `MediaController`, and never an
 * `ExoPlayer`. That boundary is the reason `:core:media` exists as a module: a feature that can
 * construct an `ExoPlayer` eventually does, and then there are two players in the process, one of
 * them not the one holding the media session -- which is how a media app ends up with a
 * notification that controls nothing.
 *
 * ### Threading
 *
 * A `MediaController` binds to a `Looper` and throws *"Player is accessed on the wrong thread"* from
 * every access off it. Everything in this class that touches one therefore runs on [mainDispatcher],
 * which is built from the main `Looper` directly rather than from `Dispatchers.Main`: the latter
 * lives in `kotlinx-coroutines-android`, which this module does not declare and which would be an
 * undeclared transitive dependency if it were used. A `Handler`-backed `Executor` is one line, is
 * `kotlinx-coroutines-core` only, and says which thread it means.
 *
 * [controller] is a `suspend fun` and may be called from any thread; it hops to the main thread
 * itself rather than making that the caller's problem. That is not politeness -- the natural call
 * site is `runBlocking` from an instrumented test thread, where a continuation resumed on the
 * main thread would resume the *coroutine* back on the calling thread and every subsequent player
 * read would throw.
 *
 * ### The ticker
 *
 * The position ticker is a **UI** concern and is separate from the progress writer's own ticker
 * (Task 8). This one samples the live player at a frame-friendly rate for a seek bar; that one
 * persists a row every few seconds. Merging them would tie how often a database is written to how
 * smooth a progress bar looks.
 *
 * It is also not redundant with the `Player.Listener` below. `onEvents` fires when something
 * *changes*; a position that is merely advancing is not an event, so without the ticker a seek bar
 * would move only when the track did.
 *
 * ### One thing a snapshot of a `MediaController` cannot promise
 *
 * `currentMediaItem` and `mediaMetadata` do not update in the same instant. Measured on `muplay37`:
 * immediately after a `seekToNextMediaItem`, a sample taken by the ticker can carry the new item's
 * `mediaId` beside the previous item's `title`. The window is shorter than one tick.
 *
 * It is left rather than papered over, and the alternative is worse than it sounds: reading the
 * title from `currentMediaItem.mediaMetadata` instead would be internally consistent but would drop
 * the *combined* metadata -- the merge of the item's own tags with the stream's -- which is exactly
 * what Media3's notification renders from. The app's own UI and its notification disagreeing
 * permanently is a worse defect than either of them lagging for a frame.
 *
 * ### What never reaches [PlaybackState]
 *
 * The stream URI. It carries an auth token and a fresh salt, the UI has no use for it, and the
 * surest way never to leak one into a log, a crash report or a screenshot is not to hand it to the
 * layer whose job is to display things. [PlaybackState.artworkUri] is the one URL that does cross,
 * because an image loader needs it, and it is subject to the same rule about not being logged.
 *
 * That URL is now **built here** rather than read off the item, and the difference is the point:
 * the `MediaItem` carries `nitrosonic-art:<coverArtId>` so that the platform media session -- which any
 * notification-listener app reads -- carries no credential, and this adapter is the in-process
 * boundary where a credentialed URL is legitimate. See [ArtworkUri] and [ArtworkUrls].
 */
@Singleton
class PlaybackConnection @Inject constructor(
  @ApplicationContext private val context: Context,
  /**
   * Where the credential goes back onto a cover URL, for this app's own UI and nowhere else.
   *
   * A `MediaItem`'s `artworkUri` is `nitrosonic-art:<coverArtId>` now, because everything on an item
   * reaches the platform media session and a Subsonic cover URL is a password equivalent (see
   * [ArtworkUri]). Coil cannot fetch that scheme, so this adapter -- which is in-process by
   * definition, it is the app's own `MediaController` -- resolves it before it reaches
   * [PlaybackState]. `feature/player` is unchanged and unaware.
   */
  private val artworkUrls: ArtworkUrls,
) {

  private val mainHandler = Handler(Looper.getMainLooper())
  private val mainExecutor = Executor { command -> mainHandler.post(command) }
  private val mainDispatcher = mainExecutor.asCoroutineDispatcher()
  private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)

  private val _state = MutableStateFlow(PlaybackState.NOTHING_PLAYING)
  val state: StateFlow<PlaybackState> = _state.asStateFlow()

  private val _mediaId = MutableStateFlow<String?>(null)

  /**
   * The current item, for whoever wants to know when it changes and not where it is. Watching
   * [state] for that keeps the position being read four times a second, screen off or not.
   */
  val mediaId: StateFlow<String?> = _mediaId.asStateFlow()

  private val _queue = MutableStateFlow(QueueSnapshot.EMPTY)

  /**
   * What is queued, read from the player's own timeline.
   *
   * A second flow rather than a field on [PlaybackState], and that is not a stylistic split.
   * [state] is republished four times a second by the ticker so the position readout moves; the
   * queue changes only when something changes it, and rebuilding a hundred-item list at 4 Hz to
   * carry a value that did not move would recompose every queue row of every subscriber for
   * nothing. So this is published from the listener alone, on the two events that can change a
   * timeline, and `MutableStateFlow`'s own equality check absorbs the rest.
   *
   * Read from the player and never maintained beside it: a car, a watch, a headset button and the
   * Assistant all edit this queue through the same media session, so any copy this process kept
   * would be wrong the first time one of them touched it.
   */
  val queue: StateFlow<QueueSnapshot> = _queue.asStateFlow()

  /**
   * Whether [state] has a position that moves. On its own because the ticker reads it, and whoever
   * collects [_state] counts among those watching it: the ticker used to keep itself awake, and
   * [forget] always found somebody to reconnect for.
   */
  private val moving = MutableStateFlow(false)

  private var controllerFuture: ListenableFuture<MediaController>? = null
  private var controller: MediaController? = null

  /**
   * The **in-flight** connection, not the resolved controller, and that distinction is the whole of
   * this field's reason to exist.
   *
   * [connect] suspends, which releases the main thread. Caching the resolved `MediaController` -- as
   * this class did -- therefore leaves a window in which a second caller sees no controller yet and
   * starts a *second* `MediaController.Builder(..).buildAsync()`. Both complete, the field keeps
   * whichever landed last, and the other one stays bound forever: the service cannot stop because
   * something is still connected to it, its `Player.Listener` keeps publishing into the same
   * [_state], and [release] cannot reach it because [release] can only release one.
   *
   * That is not a theoretical interleaving. This is a `@Singleton`; a mini-player and a now-playing
   * screen starting together is the ordinary case, and both call [controller].
   *
   * Cleared when the attempt fails **or is cancelled**, so a connection failure is retried by the
   * next caller rather than cached and re-thrown forever -- but only if it is still the current
   * attempt, or a `release()`-then-`controller()` pair would have the old attempt's completion
   * discard the new one.
   */
  private var connection: Deferred<MediaController>? = null

  private var ticker: Job? = null

  /**
   * The service can go away under a live controller -- Media3 stops a paused service, the system
   * reclaims it, a sign-out clears it -- and this class used to keep handing out the dead
   * controller: every command went nowhere and the screens said "Nothing playing" until the
   * process died. [forget] drops it, and this reconnects whenever a screen is watching
   * [state], which on a fresh service is what brings the saved queue back (see `QueueStore`).
   */
  private val reconnector = _state.subscriptionCount
    .distinctUntilChangedBy { it > 0 }
    .onEach { watching -> if (watching > 0 && connection == null) reconnect() }
    .launchIn(CoroutineScope(SupervisorJob() + mainDispatcher))

  private val listener = object : Player.Listener {
    override fun onEvents(player: Player, events: Player.Events) {
      publish(player)
      // Only the two events that can move an item in or out of the timeline, or move playback
      // between them. Every other event -- a play/pause, a seek inside one item, a speed change --
      // leaves the queue exactly as it was, and rebuilding it for those would be a hundred
      // allocations to arrive at the value already published.
      if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) {
        publishQueue(player)
      }
    }
  }

  /**
   * Connects to [NitroPlaybackService] if necessary and returns the controller.
   *
   * Callable from any thread; the returned controller is bound to the main thread and every use of
   * it belongs there.
   *
   * **One connection, however many concurrent callers.** What is shared is the in-flight
   * [connection], not the resolved controller -- see that field for the leak the second spelling
   * produces. Every caller entering this function sees either a connection already under way or
   * starts the only one there will be, because the whole `?:` runs on the main thread with no
   * suspension point inside it: `async` returns its `Deferred` before its body is dispatched, so the
   * assignment cannot be skipped over by a second caller.
   *
   * Throws `CancellationException` if [release] is called while this call is still connecting. That
   * is the honest answer -- the connection the caller asked for was torn down -- and it is what stops
   * a controller arriving after a release from re-populating the field and restarting the ticker on
   * a connection that no longer exists.
   */
  suspend fun controller(): MediaController = withContext(mainDispatcher) {
    (
      connection ?: scope.async { connect() }.also { attempt ->
        connection = attempt
        // A failed or cancelled attempt must not be the cached answer for the rest of the process's
        // life. The identity check is what keeps that from undoing a *newer* attempt: cancellation
        // resumes through the main dispatcher, so an attempt cancelled by `release()` can complete
        // one main-loop task after a caller has already started its replacement.
        attempt.invokeOnCompletion { cause ->
          if (cause != null && connection === attempt) connection = null
        }
      }
      ).await()
  }

  /**
   * Releases the controller and resets [state].
   *
   * Order matters: the ticker is cancelled *before* the controller is released, or its next tick
   * reads a released controller. Resetting to [PlaybackState.NOTHING_PLAYING] rather than leaving
   * the last frame behind means a UI that outlives the connection renders "nothing is playing"
   * instead of a track that is no longer loaded, with a progress bar frozen part-way through it.
   *
   * `cancelChildren()` covers an in-flight [connect] as well as the ticker, and both halves matter.
   * Without it, a `controller()` suspended inside `connect()` when this runs resumes afterwards,
   * assigns [controller], and starts a fresh ticker -- on a connection that was released, against a
   * `MediaController` that [release] had already handed to `MediaController.releaseFuture`. The
   * result is a permanent 4 Hz timer reading a dead controller, and it survives every subsequent
   * `release()` because the field it would have to be reached through was cleared first.
   */
  fun release() {
    scope.coroutineContext.cancelChildren()
    connection = null
    val released = controller
    // Cleared first: `release` answers with `onDisconnected`, and [forget] would take that for a
    // session that went away and connect again.
    controller = null
    released?.removeListener(listener)
    released?.release()
    // Releases the controller whenever it arrives, including one still being built by an attempt
    // the line above just cancelled.
    controllerFuture?.let { MediaController.releaseFuture(it) }
    controllerFuture = null
    publishNothing()
  }

  /**
   * Runs [block] against the session's player on the thread the controller belongs to.
   *
   * Every `MediaController` method asserts the `Looper` it was built with, so a queue edit from a
   * ViewModel coroutine -- which is on whatever dispatcher its caller was -- has to hop. Exposed
   * here rather than reconstructed by each caller because [mainDispatcher] is this class's, and a
   * second `Handler(Looper.getMainLooper())` somewhere else is a second thing to keep true.
   */
  suspend fun <T> onController(block: (MediaController) -> T): T =
    withContext(mainDispatcher) { block(controller()) }

  /**
   * Builds one controller and installs it, or throws.
   *
   * Everything after the suspension point -- the field, the listener, the first publish and the
   * ticker -- is inside this function rather than in [controller]'s `also` block on purpose: it makes
   * "a released connection installs nothing" a property of *cancellation* rather than of a flag,
   * because a cancelled coroutine never reaches the line after the suspension point.
   */
  private suspend fun connect(): MediaController {
    val future = MediaController.Builder(context, NitroPlaybackService.sessionToken(context))
      .setListener(
        object : MediaController.Listener {
          override fun onDisconnected(controller: MediaController) {
            forget(controller)
          }
        },
      )
      .buildAsync()
    controllerFuture = future
    val connected = suspendCancellableCoroutine { continuation ->
      future.addListener(
        {
          // Runs on the main thread, which is where `future.get()` hands back a controller already
          // bound to it. `resumeWith(runCatching { .. })` rather than a bare `get()`: a connection
          // failure has to arrive at the caller as its own exception, not as a coroutine that never
          // resumes.
          //
          // `suspendCancellableCoroutine`, not `suspendCoroutine`: the latter resumes a *cancelled*
          // coroutine's continuation normally (`DispatchedContinuation` resumes atomically), so the
          // installation below would run after `release()` had already torn everything down.
          continuation.resumeWith(runCatching { future.get() })
        },
        mainExecutor,
      )
    }
    controller = connected
    connected.addListener(listener)
    // Read the credentials **before** the first publish, so the first frame this app draws already
    // has artwork rather than a placeholder that fills in a tick later. `warm` is the only reason
    // `ArtworkUrls` has a synchronous accessor at all -- see its own note on why `publish` cannot
    // suspend.
    artworkUrls.warm()
    publish(connected)
    // The listener above fires on *changes*, and a controller connecting to a session that is
    // already playing has missed all of them. Without this the queue screen is empty until the next
    // track boundary -- which on an audiobook chapter is half an hour away.
    publishQueue(connected)
    startTicker(connected)
    return connected
  }

  /** The session went away under [lost]; see [reconnector]. */
  private fun forget(lost: MediaController) {
    if (controller !== lost) return
    ticker?.cancel()
    ticker = null
    lost.removeListener(listener)
    controller = null
    controllerFuture = null
    connection = null
    publishNothing()
    if (_state.subscriptionCount.value > 0) reconnect()
  }

  private fun reconnect() {
    scope.launch { runCatching { controller() } }
  }

  /**
   * Samples [player] until this connection's scope is cancelled, **while it plays and a screen
   * watches**. Nothing moves on a paused player, and what does change there arrives as an event;
   * with the screen off nobody reads the position. This used to run four times a second for as long
   * as the process lived.
   *
   * Takes the controller as an argument rather than re-reading the field: the field cannot be null
   * while the ticker runs, because [release] cancels this coroutine *before* it clears the field.
   */
  private fun startTicker(player: Player) {
    val watched = combine(moving, _state.subscriptionCount) { moving, watching -> moving && watching > 0 }
    ticker = scope.launch { tickWhile(watched, POSITION_TICK_MS) { publish(player) } }
  }

  private fun publishNothing() {
    _state.value = PlaybackState.NOTHING_PLAYING
    _mediaId.value = null
    _queue.value = QueueSnapshot.EMPTY
    moving.value = false
  }

  /**
   * Reads the whole timeline. `getMediaItemAt` and `mediaItemCount` are `Player`'s own stable API,
   * so no opt-in is needed and nothing here reaches for an `ExoPlayer` type.
   *
   * The title falls back to the media id rather than to a placeholder. An item whose metadata never
   * arrived is still a row the user queued and can remove, and a queue of five rows all reading
   * "Unknown" is a screen you cannot act on; an id is at least distinct.
   */
  private fun publishQueue(player: Player) {
    val items = (0 until player.mediaItemCount).map { index ->
      val item = player.getMediaItemAt(index)
      QueueItem(
        mediaId = item.mediaId,
        title = item.mediaMetadata.title?.toString() ?: item.mediaId,
        artist = item.mediaMetadata.artist?.toString(),
        durationMs = item.mediaMetadata.durationMs ?: 0L,
        isBook = MediaItems.isBookFile(item),
      )
    }
    _queue.value = QueueSnapshot(items = items, currentIndex = player.currentMediaItemIndex)
  }

  private fun publish(player: Player) {
    val metadata = player.mediaMetadata
    _mediaId.value = player.currentMediaItem?.mediaId
    _state.value = PlaybackState(
      isPlaying = player.isPlayingOrLoading(),
      isBuffering = player.playbackState == Player.STATE_BUFFERING,
      mediaId = player.currentMediaItem?.mediaId,
      title = metadata.title?.toString(),
      artist = metadata.artist?.toString(),
      albumTitle = metadata.albumTitle?.toString(),
      // Resolved, not copied: what the item carries is `nitrosonic-art:<coverArtId>`, and what an image
      // loader needs is a URL it can fetch. `null` until the credentials have been read, which is
      // at most one 250 ms tick and never a wrong image.
      artworkUri = artworkUrls.cachedUrlFor(metadata.artworkUri?.toString()),
      positionMs = player.currentPosition.coerceAtLeast(0L),
      // `C.TIME_UNSET` until the extractor has read the container -- and for a stream the server
      // transcodes on the fly, forever. Recognising that sentinel is this adapter's job; what to do
      // about it is `PlaybackState.durationMsOf`'s, where the fast tier can gate it.
      durationMs = PlaybackState.durationMsOf(
        playerDurationMs = player.duration.takeIf { it != C.TIME_UNSET },
        metadataDurationMs = metadata.durationMs,
      ),
      hasNext = player.hasNextMediaItem(),
      hasPrevious = player.hasPreviousMediaItem(),
      // `MediaMetadata.mediaType` is a nullable `Integer` -- genuinely null for an item built
      // without metadata -- and `MEDIA_TYPE_MIXED` is the honest answer for one, the same value
      // [PlaybackState.NOTHING_PLAYING] carries. It is not "music": claiming a type nothing
      // declared is how a book ends up rendered with music controls.
      mediaType = metadata.mediaType ?: MediaMetadata.MEDIA_TYPE_MIXED,
      // Read here rather than derived, because it is player state a car or a watch can change
      // without this process seeing the tap. The listener below refreshes on **every** `onEvents`,
      // so `EVENT_PLAYBACK_PARAMETERS_CHANGED` is already one of the events that republishes -- the
      // readout does not freeze at whatever the speed was when the item changed. Checked rather
      // than assumed: there is no explicit event list in this class to add it to.
      speed = player.playbackParameters.speed,
      // `player.playerError` rather than an `onPlayerError` override, and the difference is not
      // stylistic. `onPlayerError` is an *event*: a screen that subscribes after it fires -- a
      // player opened from the mini player after a track already failed, a process the system
      // restarted -- never learns. `playerError` is *state*, held by the player until something
      // calls `prepare()`, so every subscriber sees it whenever they arrive. `onEvents` already
      // fires for `EVENT_PLAYER_ERROR`, so no new listener is needed to publish it promptly.
      failure = PlaybackFailure.of(player.playerError?.errorCode),
      repeat = Repeat.of(
        mode = player.repeatMode,
        supported = player.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE),
      ),
      libraryId = MediaItems.libraryIdOf(metadata),
      artistId = MediaItems.artistIdOf(metadata),
      albumId = MediaItems.albumIdOf(metadata),
    )
    moving.value = _state.value.isPlaying
  }

  companion object {
    /** ~4 Hz. Smooth enough for a seek bar, cheap enough to run while the screen is on. */
    const val POSITION_TICK_MS = 250L
  }
}
