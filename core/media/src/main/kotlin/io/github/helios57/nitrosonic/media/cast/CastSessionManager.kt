package io.github.helios57.nitrosonic.media.cast

import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.helios57.nitrosonic.cast.control.UpnpRenderer
import io.github.helios57.nitrosonic.cast.discovery.CastDevice
import io.github.helios57.nitrosonic.cast.http.CastHttpClient
import io.github.helios57.nitrosonic.cast.route.CastRouter
import io.github.helios57.nitrosonic.cast.session.CastSession
import io.github.helios57.nitrosonic.cast.session.CastSessionState
import io.github.helios57.nitrosonic.cast.soap.SoapClient
import io.github.helios57.nitrosonic.media.ArtworkUrls
import io.github.helios57.nitrosonic.media.MediaItems
import io.github.helios57.nitrosonic.media.TranscodeSeekSupport
import io.github.helios57.nitrosonic.media.NitroPlayer
import io.github.helios57.nitrosonic.media.PauseRewind
import io.github.helios57.nitrosonic.media.PlaybackOutputSwitch
import io.github.helios57.nitrosonic.media.ProgressWriter
import io.github.helios57.nitrosonic.media.ResumeTarget
import io.github.helios57.nitrosonic.media.di.CastCommands
import java.time.Clock
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Starts and ends a cast session, and moves playback between the phone and a speaker **without
 * losing the listener's place**.
 *
 * The handover is four steps and their **order is load-bearing**:
 *
 * 1. write the outgoing player's position to `media_progress`;
 * 2. arm a one-shot [ResumeTarget] for that media id;
 * 3. `setMediaItems` on the incoming player -- through `NitroPlayer`, like every other caller;
 * 4. the policy answers the armed target once, then delegates forever after.
 *
 * Step 1 comes before step 2 so that a process death mid-handover leaves the position **durable**:
 * the ordinary resume path finds it. Arming first and writing second loses it on exactly the crash
 * a handover is most likely to provoke. No in-process test can observe that ordering -- swapping
 * the two lines fails nothing, which is why it is written here as well as asserted in the half that
 * is observable (that the row is written at all).
 *
 * This class defines **no** resume mechanism and **no** progress path of its own. Both are the
 * playback core's, and this decorates them: [OneShotResumePolicy] wraps whatever `ResumePolicy` is
 * bound, and the write goes through [ProgressWriter.write], which is a read-modify-write that
 * preserves the columns it does not own. That is why a listener's per-book speed survives a cast
 * and why a column added later is preserved for free.
 *
 * ### Threading
 *
 * [castTo] and [stopCasting] read and write `Player`s, so they run on the **player's application
 * thread** -- the main looper. Everything that talks to a speaker is suspending socket work and
 * runs on [scope], which is not that thread. A session that fails or vanishes reports from a
 * background coroutine, so [handleSessionState] posts the hand-back onto the main looper rather
 * than touching a player from wherever the poll happened to be.
 */
@Singleton
class CastSessionManager @Inject constructor(
  private val switch: PlaybackOutputSwitch,
  private val oneShot: OneShotResumePolicy,
  /**
   * A [Provider], not the router itself, because building a [CastRouter] builds a
   * [io.github.helios57.nitrosonic.cast.proxy.MediaProxyServer], and building one **binds a listening socket**. This
   * class is injected by the playback service, which runs whenever anything plays; a socket open
   * from the first note of local playback until the app dies is a capability nobody asked for. The
   * first `get()` is the first cast.
   */
  private val router: Provider<CastRouter>,
  private val soap: SoapClient,
  private val http: CastHttpClient,
  private val clock: Clock,
  /**
   * Resolves an item's credential-free `nitrosonic-art:` URI into the URL this phone fetches a cover
   * from. See [io.github.helios57.nitrosonic.media.ArtworkUri] for why the item does not carry one.
   */
  private val artworkUrls: ArtworkUrls,
  private val transcodeSeek: TranscodeSeekSupport,
  private val keepAwake: CastKeepAwake,
  @CastCommands private val scope: CoroutineScope,
) {

  private val _state = MutableStateFlow<CastSessionState>(CastSessionState.Idle)
  val state: StateFlow<CastSessionState> = _state.asStateFlow()

  /**
   * The remote player, while one is installed.
   *
   * Held here as well as in [PlaybackOutputSwitch] because the switch's type is `Player` by design
   * -- that is what lets the service know nothing about UPnP -- and the picker needs the speaker's
   * name and its volume, which are this type's.
   */
  var castPlayer: UpnpPlayer? = null
    private set

  /**
   * The one writer that follows the switch.
   *
   * Handed over rather than injected because `ProgressWriter` is constructed by the playback
   * service, around the player the service just built, and is not in the object graph. One writer
   * and not two: a second writer on a second player races the first for the same `media_progress`
   * row, and the loser's value is whatever it read before the winner wrote.
   */
  private var progressWriter: ProgressWriter? = null

  /** The UDN of the speaker [castPlayer] drives. */
  private var castUdn: String? = null

  /**
   * Which cast is the current one. Moves on with every new cast **and** every hand-back.
   *
   * A session reports from a background coroutine and is released asynchronously, so a report can
   * arrive after its session stopped mattering: the `Idle` of a release would erase the failure that
   * caused it, and the last word of the speaker just left would end the one just chosen.
   */
  @Volatile
  private var currentCast = 0

  /** One handover at a time: both directions suspend half way, to write the position down. */
  private val handovers = Mutex()

  /** The speaker given up last, and the player that may still be on its way to stopping it. */
  private var leaving: Pair<String?, UpnpPlayer>? = null

  private val mainScope = CoroutineScope(
    SupervisorJob() +
      Executor { command -> Handler(Looper.getMainLooper()).post(command) }.asCoroutineDispatcher(),
  )

  /** Called once, by the playback service, with the writer it built around the local player. */
  fun useProgressWriter(writer: ProgressWriter) {
    progressWriter = writer
  }

  /**
   * Move playback to [device].
   *
   * Call on the player's application thread. Returns as soon as the incoming player has been told
   * what to play; the speaker's own answer arrives through [state] and through the player's
   * listeners.
   *
   * Choosing another speaker while one is playing moves playback over and silences the first.
   * Choosing the one that is already playing changes nothing.
   */
  // `incoming` is a [NitroPlayer], and `NitroPlayer` is a `ForwardingPlayer`, which is `@UnstableApi` --
  // so `prepare()` and `play()` resolve to `ForwardingPlayer`'s members rather than `Player`'s and
  // are opt-in. `local.prepare()` in `handBackTo` is not flagged, because that receiver is typed
  // `Player`: which declaration a call resolves to is what decides this, not the method name.
  //
  // `androidx.annotation.OptIn`, not `kotlin.OptIn`: Media3's marker is an
  // `androidx.annotation.RequiresOptIn`, invisible to the Kotlin compiler, so the omission compiles
  // clean and fails much later at `lintDebug`. This file arrived on master having done exactly
  // that -- green in its own worktree, red on the first `--no-build-cache check` after the merge.
  @androidx.annotation.OptIn(UnstableApi::class)
  suspend fun castTo(device: CastDevice): Unit = handovers.withLock {
    val outgoing = switch.current() ?: return
    val previous = castPlayer
    if (previous != null && castUdn == device.udn) return
    val cast = ++currentCast
    _state.value = CastSessionState.Connecting(device.friendlyName, device.udn)
    // The `Stop` still on its way to this very speaker would silence what is about to start.
    leaving?.takeIf { (udn, _) -> udn == device.udn }?.let { (_, player) ->
      withTimeoutOrNull(LEAVE_TIMEOUT_MS) { player.awaitCommands() }
    }
    leaving = previous?.let { castUdn to it }
    val handover = snapshot(outgoing)

    val remote = UpnpPlayer(
      looper = Looper.getMainLooper(),
      scope = scope,
      nowMs = clock::millis,
      // A `MediaItem` carries `nitrosonic-art:<coverArtId>` so that nothing on the platform media
      // session carries a credential (see `ArtworkUri`). The cast proxy still has to fetch the real
      // bytes from Navidrome, so this is where the credential goes back on -- in this process, for
      // a URL that reaches `ProxyRegistry.publishArtwork` and stops there.
      artworkUrl = artworkUrls::urlFor,
    ) { onPlaybackChanged ->
      CastSession(
        device = device,
        renderer = UpnpRenderer(device, soap, http),
        router = router.get(),
        scope = scope,
        nowMs = clock::millis,
        onPlaybackChanged = onPlaybackChanged,
        onSessionStateChanged = { state -> handleSessionState(cast, state) },
      )
    }
    castPlayer = remote
    castUdn = device.udn
    // Wrapped in the same seam the local player wears, and that is not symmetry for its own sake:
    // an unwrapped remote would be the one code path in this application that can set a playback
    // position, sitting inside the object a `MediaController` in a car reaches.
    val incoming = NitroPlayer(remote, oneShot, pauseRewind = PauseRewind(clock))

    // 1 then 2 -- see this class's KDoc.
    handover?.let {
      // `gainDb = null` is "this handover has nothing to say about the gain", which the writer
      // reads as *preserve what is stored*. The alternative -- re-reading the item's ReplayGain
      // extras here -- would be a second place that decides what a row's `gainDb` means.
      progressWriter?.write(it.mediaId, it.positionMs, finished = false, gainDb = null)
      oneShot.armFor(it.mediaId, ResumeTarget(it.index, it.positionMs))
    }

    switch.installRemote(incoming)
    // Before `setMediaItems`, and synchronously: a writer still pointed at the paused local player
    // records nothing at all while a book plays on a speaker, and nobody finds out until they lose
    // their place.
    progressWriter?.attach(incoming)
    keepAwake.follow(incoming)
    // Only now, when nothing reads from it any more. See `handBackTo`.
    previous?.let { runCatching { it.release() } }
    // 3: an ordinary `setMediaItems`, with a zero position. The seam is fed, not bypassed -- the
    // position comes from the policy, which is what step 2 armed.
    incoming.setMediaItems(handover?.items.orEmpty().toMutableList(), handover?.index ?: 0, 0L)
    incoming.prepare()
    incoming.repeatMode = handover?.repeatMode ?: Player.REPEAT_MODE_OFF
    if (handover?.wasPlaying == true) incoming.play()
  }

  /** Back to the phone, at the second the speaker had reached. Call on the application thread. */
  suspend fun stopCasting(): Unit = handovers.withLock {
    handBackTo(forcePaused = false)
    _state.value = CastSessionState.Idle
  }

  /**
   * The playback service is going away and has released whatever was playing.
   *
   * This class is a `@Singleton` and outlives it: the next service brings a new local player, and
   * must not find a cast that is not there. Call on the application thread.
   */
  fun onServiceDestroyed() {
    currentCast++
    castPlayer = null
    castUdn = null
    progressWriter = null
    keepAwake.follow(null)
    _state.value = CastSessionState.Idle
  }

  /**
   * Every state the current session reports, and the two that end it.
   *
   * A speaker that failed or vanished hands playback back **paused**. The spec says playback
   * stopping when the phone leaves the network is intended behaviour; losing the listener's place
   * is not, and neither is starting audio out of a phone's own loudspeaker in somebody's pocket.
   */
  private fun handleSessionState(cast: Int, state: CastSessionState) {
    if (cast != currentCast) return
    _state.value = state
    if (state !is CastSessionState.Failed && state !is CastSessionState.Lost) return
    mainScope.launch {
      handovers.withLock { if (cast == currentCast) handBackTo(forcePaused = true) }
    }
  }

  // `remote.release()`: the receiver is the `UpnpPlayer` built above, a `SimpleBasePlayer`, and
  // `release()` is that class's `@UnstableApi` member. See `castTo`'s note for why the compiler
  // cannot see this.
  @androidx.annotation.OptIn(UnstableApi::class)
  private suspend fun handBackTo(forcePaused: Boolean) {
    val remote = castPlayer ?: return
    val local = switch.localPlayer() ?: return
    val active = switch.current() ?: return
    currentCast++
    castPlayer = null

    val handover = snapshot(active)
    handover?.let {
      // The same two steps in the same order, in the other direction.
      progressWriter?.write(it.mediaId, it.positionMs, finished = false, gainDb = null)
      oneShot.armFor(it.mediaId, ResumeTarget(it.index, it.positionMs))
    }

    switch.returnToLocal()
    // Re-pointed **before** the remote is released, so the writer detaches its listener from a
    // player that still answers. A released `SimpleBasePlayer` is not a good place to be tidying up
    // from, and the failure would be a stack trace during a speaker outage.
    progressWriter?.attach(local)
    keepAwake.follow(null)
    runCatching { remote.release() }
    leaving = castUdn to remote
    castUdn = null
    // The session's own `release()` revokes too; this is here because the commonest reason to hand
    // back is that the speaker stopped answering, and that path has already thrown once. A proxy
    // still serving after its session has ended is a capability lying on the LAN with nobody
    // watching it.
    runCatching { router.get().revokeAll() }

    local.setMediaItems(handover?.items.orEmpty().toMutableList(), handover?.index ?: 0, 0L)
    local.prepare()
    // Also when it was off: the phone's own player still has what it was left at.
    handover?.let { local.repeatMode = it.repeatMode }
    if (!forcePaused && handover?.wasPlaying == true) local.play()
  }

  private data class Handover(
    val mediaId: String,
    val positionMs: Long,
    val index: Int,
    val items: List<MediaItem>,
    val wasPlaying: Boolean,
    val repeatMode: Int,
  )

  private fun snapshot(player: Player): Handover? {
    val mediaId = player.currentMediaItem?.mediaId ?: return null
    return Handover(
      mediaId = mediaId,
      // A player with no timeline reports `C.TIME_UNSET`, which is negative; a negative position in
      // `media_progress` would sort ahead of every real one.
      positionMs = player.currentPosition.coerceAtLeast(0L),
      index = player.currentMediaItemIndex,
      items = (0 until player.mediaItemCount).map { fromItsStart(player.getMediaItemAt(it)) },
      // Not `isPlaying`, which is false while it buffers: casting in the first second of a track
      // used to arrive on the speaker paused.
      wasPlaying = player.playWhenReady && player.playbackState != Player.STATE_ENDED,
      repeatMode = player.repeatMode,
    )
  }

  /**
   * A transcode that was seeked carries a URL that begins inside the track, and [Handover.positionMs]
   * is counted from the track's own start. Handed over together they are out by the seek.
   */
  private fun fromItsStart(item: MediaItem): MediaItem =
    if (MediaItems.timeOffsetMsOf(item) == 0L) item else transcodeSeek.reissue(item, 0)

  private companion object {
    /** How long a speaker gets to finish stopping before it is given something new to play. */
    const val LEAVE_TIMEOUT_MS = 3_000L
  }
}
