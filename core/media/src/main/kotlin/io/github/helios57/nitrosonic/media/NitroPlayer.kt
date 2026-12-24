package io.github.helios57.nitrosonic.media

import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import io.github.helios57.nitrosonic.model.SkipLengths
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The structural enforcement of spec §3.
 *
 * **All six** `setMediaItem(s)` overloads are overridden and funnelled into one place, so no code
 * path -- not a `MediaController` in a car, not a headset button, not a feature written next year --
 * can set a playback position. Only [resumePolicy] can. Miss one overload and the guarantee is gone
 * entirely, which is why `NitroPlayerTest` counts the policy's calls rather than merely checking that
 * one of them happened, and why it drives each overload through a policy answering a **non-zero**
 * position: an overload that was left un-overridden still lands the player at 0, which is
 * indistinguishable from a correctly-resolved `NeverResume`.
 *
 * (The idea is Voice's. Voice is GPL and none of it was read: this is written from spec §3's
 * description, which is what the licence constraint requires.)
 *
 * ### What is discarded, and what is emphatically not
 *
 * The caller's **position** is discarded. The caller's **index** is not: it is handed to
 * [ResumePolicy.resolve] as `requestedIndex` and [NeverResume] returns it unchanged, so
 * `setMediaItems(album, 3, 0L)` still starts on track 3. That is the whole reason the policy's
 * signature takes an index at all -- an index is queue membership, a position is progress -- and it
 * is what keeps this seam compatible with Task 6's fix to `PlaybackLauncher`, which exists precisely
 * so that "play track 3 of this album" starts on track 3. `NitroPlayerTest` asserts both halves of that
 * sentence in one observation: 30 seconds asked for, zero delivered; index 1 asked for, index 1
 * delivered.
 *
 * The overloads that take a `resetPosition` flag ignore it, deliberately: `resetPosition = false`
 * means "keep the current position", which is precisely the caller-chosen position this class exists
 * to remove. The policy is asked instead, every time. Those overloads name no index either, so the
 * requested index they report is 0 -- Media3's own default for them.
 *
 * One place besides the policy may name a position: the item itself, when it is the song a restored
 * queue stopped at ([MediaItems.resumingAt]). It counts once, and never for a book.
 *
 * ### Threading
 *
 * Every override runs on the player's application thread, because `ForwardingPlayer` does no
 * thread-hopping and Media3 requires it. [ResumePolicy]'s own documentation therefore forbids a
 * blocking implementation, and this is the call site that makes that a hard requirement rather
 * than a preference.
 */
// `androidx.annotation.OptIn`, not `kotlin.OptIn` -- see `NitroPlayerFactory` for the full argument.
// `ForwardingPlayer` is `@UnstableApi`, which the Kotlin compiler cannot see at all; without this
// the file compiles clean and `check` fails much later at `lintDebug` with `UnsafeOptInUsageError`.
@OptIn(UnstableApi::class)
class NitroPlayer(
  player: Player,
  private val resumePolicy: ResumePolicy,
  private val transcodeSeek: TranscodeSeekSupport = TranscodeSeekSupport.None,
  private val pauseRewind: PauseRewind? = null,
) : ForwardingPlayer(player) {

  /** How far the skip buttons go in a book: notification, headset, car, watch. */
  var bookSkips: SkipLengths = SkipLengths()

  /** Every listener added through this class, so its own command changes can reach them. */
  private val listeners = CopyOnWriteArrayList<Player.Listener>()

  /** On the player's own application thread, which is where Media3 requires a callback to arrive. */
  private val announcements = Handler(player.applicationLooper)

  private var announcedCommands: Player.Commands? = null

  /** Whether the queue may hold an item whose URL begins inside its track. */
  private var holdsReissued = false

  init {
    // On the WRAPPED player, so this class hears every event without competing with the listeners
    // its own callers registered. `onEvents` rather than the individual callbacks: the command set
    // here depends on the current item, and every event that can change which item is current --
    // a timeline change, a transition, a `replaceMediaItem` -- arrives inside one.
    player.addListener(
      object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = scheduleCommandAnnouncement()

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
          if (!playWhenReady) pauseRewind?.paused()
        }

        override fun onPositionDiscontinuity(
          oldPosition: Player.PositionInfo,
          newPosition: Player.PositionInfo,
          reason: Int,
        ) {
          if (reason == Player.DISCONTINUITY_REASON_SEEK) pauseRewind?.forget()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
          pauseRewind?.forget()
          if (!holdsReissued) return
          if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT && offsetBaseMs() > 0L) seekCurrentTo(0L)
          restoreTheTracksLeftBehind()
        }
      },
    )
  }

  override fun setMediaItem(mediaItem: MediaItem) = setResolved(listOf(mediaItem), 0)

  override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) =
    setResolved(listOf(mediaItem), 0)

  override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) =
    setResolved(listOf(mediaItem), 0)

  override fun setMediaItems(mediaItems: MutableList<MediaItem>) = setResolved(mediaItems, 0)

  override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) =
    setResolved(mediaItems, 0)

  override fun setMediaItems(
    mediaItems: MutableList<MediaItem>,
    startIndex: Int,
    startPositionMs: Long,
  ) = setResolved(mediaItems, startIndex)

  /**
   * The one place a queue is actually set. Note what is *not* a parameter: the caller's position.
   *
   * A `private` funnel rather than six bodies, so "the position comes from the policy" is one line
   * that six overloads share instead of six lines that have to agree.
   */
  private fun setResolved(mediaItems: List<MediaItem>, requestedIndex: Int) {
    val target = resumePolicy.resolve(mediaItems.map { it.mediaId }, requestedIndex)
    // A book is heard from front to back, and ends. With repeat left on from the music before it,
    // it would start again instead, and the end is what marks it as finished. Shuffle, which a car
    // or a watch can turn on and no screen here can turn off, would play its files in any order.
    if (mediaItems.any(MediaItems::isBookFile)) {
      super.setRepeatMode(Player.REPEAT_MODE_OFF)
      super.setShuffleModeEnabled(false)
    }
    val queue = mediaItems.mapTo(mutableListOf()) { MediaItems.resumed(fromItsStart(it)) }
    val startPositionMs = target.startPositionMs.takeIf { it > 0L }
      ?: mediaItems.getOrNull(target.startIndex)?.let(MediaItems::resumeAtMsOf)
      ?: 0L
    val startsLater = queue.getOrNull(target.startIndex)?.let { startingAt(it, startPositionMs) }
    if (startsLater == null) {
      super.setMediaItems(queue, target.startIndex, startPositionMs)
    } else {
      queue[target.startIndex] = startsLater
      super.setMediaItems(queue, target.startIndex, 0L)
    }
  }

  // ---- Transcoded seek (Task 12) -------------------------------------------------------------
  //
  // Everything below is about ONE thing: a stream the server is transcoding right now has no
  // `Content-Length` and answers `Accept-Ranges: none`, so `super.seekTo` on it either does
  // nothing or resolves against a length the player does not have. Nothing throws. See
  // `TranscodeSeek` for the decision and `TranscodeOffsetSupport` for the capability gate.
  //
  // **This does not weaken the seam above.** A re-issued item is prepared at position `0` -- the
  // offset lives in the URI, not in a position argument -- so it is still true that no
  // caller-supplied position reaches the wrapped player. What reaches it is a different URI.

  // ---- Starting again ------------------------------------------------------------------------

  override fun play() {
    rewindAfterPause()
    super.play()
  }

  override fun setPlayWhenReady(playWhenReady: Boolean) {
    if (playWhenReady) rewindAfterPause()
    super.setPlayWhenReady(playWhenReady)
  }

  private fun rewindAfterPause() {
    if (playWhenReady) return
    pauseRewind?.resumeFrom(isBook(), currentPosition)?.let(::seekCurrentTo)
  }

  private fun isBook(): Boolean = currentMediaItem?.let(MediaItems::isBookFile) == true

  /**
   * What Media3 calls when Play is pressed on a player that has reached the end.
   *
   * Its own answer is the default position of the *current* item, which at the end of a queue is the
   * last one: Play after an album replayed its last track, and after a book its last chapter. A
   * finished queue starts again from the top.
   */
  override fun seekToDefaultPosition() {
    val first = currentTimeline.getFirstWindowIndex(shuffleModeEnabled)
    when {
      playbackState != Player.STATE_ENDED || first == C.INDEX_UNSET -> super.seekToDefaultPosition()
      // A re-issued transcode's own zero is wherever it was last seeked to.
      first == currentMediaItemIndex && offsetBaseMs() > 0L -> seekCurrentTo(0L)
      else -> super.seekToDefaultPosition(first)
    }
  }

  override fun seekTo(positionMs: Long) = seekCurrentTo(positionMs)

  /**
   * A seek that names an item.
   *
   * An index other than the current one is queue navigation, and its position is the caller's: this
   * class guards `setMediaItem(s)`, which is where a queue is chosen. Only how the position is
   * reached depends on the target item, because a live transcode cannot start inside itself.
   */
  override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
    if (mediaItemIndex == currentMediaItemIndex) {
      seekCurrentTo(positionMs)
      return
    }
    val startsLater = if (mediaItemIndex !in 0 until mediaItemCount) null
    else startingAt(getMediaItemAt(mediaItemIndex), positionMs)
    if (startsLater == null) {
      super.seekTo(mediaItemIndex, positionMs)
    } else {
      wrappedPlayer.replaceMediaItem(mediaItemIndex, startsLater)
      wrappedPlayer.seekTo(mediaItemIndex, 0L)
    }
  }

  /** The wrapped player takes the re-issued stream's zero, and its clock, for the track's own. */
  override fun seekToPrevious() {
    when {
      offsetBaseMs() == 0L -> super.seekToPrevious()
      hasPreviousMediaItem() && currentPosition <= maxSeekToPreviousPosition -> seekToPreviousMediaItem()
      else -> seekCurrentTo(0L)
    }
  }

  /** [item] as a stream that begins at [positionMs], or null where an ordinary start gets there. */
  private fun startingAt(item: MediaItem, positionMs: Long): MediaItem? {
    if (positionMs <= 0L) return null
    val method = transcodeSeek.methodFor(item, positionMs) as? SeekMethod.ReissueWithOffset
    if (method == null || transcodeSeek.isWholeOnPhone(item)) return null
    return reissued(item, method.timeOffsetSeconds)
  }

  private fun reissued(item: MediaItem, timeOffsetSeconds: Int): MediaItem {
    if (timeOffsetSeconds > 0) holdsReissued = true
    return transcodeSeek.reissue(item, timeOffsetSeconds)
  }

  /** [item] as the whole track, whatever part of it was asked for the last time it played. */
  private fun fromItsStart(item: MediaItem): MediaItem =
    if (MediaItems.timeOffsetMsOf(item) == 0L) item else transcodeSeek.reissue(item, 0)

  /** A track that was seeked and then left would begin at that second when the queue returns to it. */
  private fun restoreTheTracksLeftBehind() {
    for (index in 0 until wrappedPlayer.mediaItemCount) {
      if (index == wrappedPlayer.currentMediaItemIndex) continue
      val item = wrappedPlayer.getMediaItemAt(index)
      if (MediaItems.timeOffsetMsOf(item) > 0L) wrappedPlayer.replaceMediaItem(index, fromItsStart(item))
    }
    holdsReissued = offsetBaseMs() > 0L
  }

  private fun seekCurrentTo(positionMs: Long) {
    val item = currentMediaItem
    if (item == null) {
      super.seekTo(positionMs)
      return
    }
    when (val method = seekMethodFor(item, positionMs)) {
      SeekMethod.InPlace -> super.seekTo(positionMs)
      // Withdrawn, not swallowed: `isCommandAvailable` already said no, so nothing in a
      // well-behaved controller can reach this. Reaching it anyway must not move the bar.
      SeekMethod.NotOffered -> Unit
      is SeekMethod.ReissueWithOffset -> {
        val index = currentMediaItemIndex
        val wasPlaying = playWhenReady
        // `replaceMediaItem`, not `setMediaItem`: the rest of the queue is untouched, so a seek
        // inside track 4 of a shuffle does not discard tracks 5 onwards. And it goes to the
        // WRAPPED player rather than through this class's own overrides because it is not a new
        // user request -- nothing is being decided here that the seam has not already decided,
        // and routing it through `setMediaItem` would hand the whole queue back to the resume
        // policy in the middle of a seek.
        wrappedPlayer.replaceMediaItem(index, reissued(item, method.timeOffsetSeconds))
        wrappedPlayer.seekTo(index, 0L)
        wrappedPlayer.prepare()
        wrappedPlayer.playWhenReady = wasPlaying
      }
    }
  }

  /**
   * How far into the real track the wrapped player's zero is, read off the **current item** rather
   * than held in a field here.
   *
   * A field would have to be reset on every item transition and by every `setMediaItem(s)`
   * overload, and one that is a single transition stale reports a position from the previous track.
   * `MediaItems.KEY_TIME_OFFSET_MS` travels with the item that has the offset in its URI, so there
   * is nothing to reset and no way to forget.
   */
  private fun offsetBaseMs(): Long = currentMediaItem?.let { MediaItems.timeOffsetMsOf(it) } ?: 0L

  // Every position this player reports is real-track time. A UI showing the re-issued stream's own
  // clock would jump to 0:00 on every seek and count up from there -- a seek that worked,
  // displayed as one that did not.
  override fun getCurrentPosition(): Long = offsetBaseMs() + super.getCurrentPosition()

  override fun getContentPosition(): Long = offsetBaseMs() + super.getContentPosition()

  override fun getBufferedPosition(): Long = offsetBaseMs() + super.getBufferedPosition()

  /**
   * The whole track's duration, not what is left of it.
   *
   * Observable only when the offset stream came back with a length, which for Navidrome means it
   * was served out of its **transcoding cache** rather than produced live (measured: a warm
   * `timeOffset=20` entry answers `Content-Length: 100449` and `Accept-Ranges: bytes`, a cold one
   * answers chunked with neither). On a live transcode `super.getDuration()` is `C.TIME_UNSET` and
   * this override provably changes nothing -- which is why the device test that gates it warms the
   * entry first rather than hoping.
   */
  override fun getDuration(): Long = withOffsetBase(super.getDuration())

  override fun getContentDuration(): Long = withOffsetBase(super.getContentDuration())

  private fun withOffsetBase(durationMs: Long): Long =
    if (durationMs == C.TIME_UNSET) C.TIME_UNSET else offsetBaseMs() + durationMs

  /**
   * Seeking backward and forward go through the same decision as any other seek.
   *
   * Overridden because `ForwardingPlayer` delegates them to the **wrapped** player, which resolves
   * them against its own position and its own timeline -- so on a re-issued transcode they would
   * jump relative to the re-issued stream's zero and, on a live one, do nothing at all. Advertising
   * [Player.COMMAND_SEEK_BACK] and [Player.COMMAND_SEEK_FORWARD] on a transcode (see
   * [getAvailableCommands]) is only honest if they actually work, and this is what makes them.
   *
   * `currentPosition` here is this class's own, so the arithmetic is in real-track time.
   */
  override fun seekBack() = seekCurrentTo((currentPosition - seekBackIncrement).coerceAtLeast(0L))

  override fun seekForward() {
    val target = currentPosition + seekForwardIncrement
    seekCurrentTo(if (duration == C.TIME_UNSET) target else minOf(target, duration))
  }

  /** The lengths the listener picked for books, so a headset skips as far as the screen does. */
  override fun getSeekBackIncrement(): Long =
    if (isBook()) bookSkips.backMs else super.getSeekBackIncrement()

  override fun getSeekForwardIncrement(): Long =
    if (isBook()) bookSkips.forwardMs else super.getSeekForwardIncrement()

  /**
   * The honest form of spec section 4's *"unsupported features are silent no-ops, not errors"* --
   * and, in the other direction, the reason a transcode can be seeked at all.
   *
   * Both this and [getAvailableCommands] are overridden, and both are needed: Media3's transport
   * controls and **`MediaSession`'s own permission check** read the command *set*, while
   * application code asks the single-command question. Answering them differently is a UI that
   * disables a button the code still honours, or the reverse.
   *
   * ### Why the answer is *added*, not only removed
   *
   * Measured on the device: an `ExoPlayer` playing a live transcode does not offer
   * `COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM` at all, because `ProgressiveMediaSource` reports a stream
   * with no `Content-Length` as an unseekable timeline window -- correctly, for a byte-range seek.
   * So leaving `super`'s answer alone would have made the whole feature unreachable from the app:
   * the session would refuse a controller's `seekTo` before `NitroPlayer` ever saw it, and the only
   * tests that passed would be the ones that call this class directly.
   *
   * This player *can* seek that stream, by re-issuing its URI. Saying so is the point.
   */
  override fun isCommandAvailable(command: Int): Boolean =
    if (command in SEEK_COMMANDS) {
      when (seekMethodForCurrentItem()) {
        SeekMethod.NotOffered -> false
        is SeekMethod.ReissueWithOffset -> true
        else -> super.isCommandAvailable(command)
      }
    } else {
      super.isCommandAvailable(command)
    }

  override fun getAvailableCommands(): Player.Commands =
    when (seekMethodForCurrentItem()) {
      SeekMethod.NotOffered ->
        Player.Commands.Builder().addAll(super.getAvailableCommands())
          .removeAll(*SEEK_COMMANDS).build()
      is SeekMethod.ReissueWithOffset ->
        Player.Commands.Builder().addAll(super.getAvailableCommands())
          .addAll(*SEEK_COMMANDS).build()
      else -> super.getAvailableCommands()
    }

  /**
   * How the current item would be seeked, asked at position zero because the *method* does not
   * depend on the target -- only the offset inside [SeekMethod.ReissueWithOffset] does.
   *
   * [SeekMethod.InPlace] for no item at all, which is `super`'s answer and therefore no change.
   */
  private fun seekMethodForCurrentItem(): SeekMethod =
    currentMediaItem?.let { seekMethodFor(it, 0L) } ?: SeekMethod.InPlace

  /**
   * A transcode that is whole on the phone is a file like any other, so it is seeked as one: a kept
   * song has to seek with no server there to start it later.
   *
   * The bytes alone do not settle it, because they can become whole while the item plays. It was
   * prepared as a stream with no length then, and an in-place seek on that restarts it at zero.
   */
  private fun seekMethodFor(item: MediaItem, positionMs: Long): SeekMethod {
    val method = transcodeSeek.methodFor(item, positionMs)
    val inPlace = method != SeekMethod.InPlace &&
      isSeekableOrNotReadYet() && transcodeSeek.isWholeOnPhone(item)
    return if (inPlace) SeekMethod.InPlace else method
  }

  private fun isSeekableOrNotReadYet(): Boolean {
    val timeline = wrappedPlayer.currentTimeline
    if (timeline.isEmpty) return false
    val window = timeline.getWindow(wrappedPlayer.currentMediaItemIndex, Timeline.Window())
    return window.isSeekable || window.isPlaceholder
  }

  // ---- announcing a command set the wrapped player does not know it has ----------------------
  //
  // MEASURED, and the whole feature was unreachable from the app without it. Two mechanisms, and
  // the second is the one that actually bit:
  //
  //  1. `MediaControllerImplBase.seekTo(long)` starts with `if (!isPlayerCommandAvailable(
  //     COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) return;` -- read off the 1.11.0 bytecode -- and the
  //     set it checks is the one the **session pushed to it**, not one it re-reads. The session
  //     pushes on `Player.Listener.onAvailableCommandsChanged`, passing the *argument* through
  //     (`MediaSessionImpl$PlayerListener`, same bytecode), and
  //     `ForwardingPlayer.ForwardingListener` forwards the WRAPPED player's commands verbatim. A
  //     transcode this server is producing live is not seekable to `Mp3Extractor`, so `ExoPlayer`
  //     never fires that callback with the seek command in it.
  //  2. That same callback is what makes `MediaSessionImpl` **rebuild and republish its
  //     `PlayerInfo`** -- and therefore re-read *this* object's `getCurrentPosition`. Without an
  //     announcement the session keeps the position it last published, because the discontinuity
  //     `replaceMediaItem` produces carries the wrapped player's own zero.
  //
  // Both were measured by hand: with the body of `scheduleCommandAnnouncement` removed,
  // `TranscodeSeekSessionTest` times out with `canSeek=true position=593 duration=30024` -- the
  // command granted, the seek accepted, and the session still reporting where it was before it.
  //
  // So this class announces its own answer. Three details are load-bearing:
  //
  //  * The announcement is **posted**, not sent inline. `ForwardingListener` will forward the
  //    wrapped player's own (unmodified) commands to the same listeners during the current event
  //    batch, and the last write wins; a post lands after that batch.
  //  * Listeners are tracked here as well as forwarded to `super`, because `ForwardingPlayer`
  //    exposes no way to reach them and gives each one a private wrapper.
  //  * Only a **change** is announced. Without the comparison this posts a callback on every
  //    player event, for a value that almost never moves.

  override fun addListener(listener: Player.Listener) {
    listeners.addIfAbsent(listener)
    super.addListener(listener)
  }

  override fun removeListener(listener: Player.Listener) {
    listeners.remove(listener)
    super.removeListener(listener)
  }

  /**
   * Releases the wrapped player, dropping any announcement still queued.
   *
   * `removeCallbacksAndMessages` and **no `released` flag**, which was tried first and is provably
   * dead code: the handler posts to the player's application looper, and Media3 requires `release`
   * to be called on that same thread, so a pending announcement cannot be running while this
   * method is. A guard that can never take its other arm is an uncoverable branch and a reader's
   * false impression that the case was thought about.
   */
  override fun release() {
    announcements.removeCallbacksAndMessages(null)
    super.release()
  }

  private fun scheduleCommandAnnouncement() {
    announcements.post {
      val commands = availableCommands
      if (commands == announcedCommands) return@post
      announcedCommands = commands
      listeners.forEach { it.onAvailableCommandsChanged(commands) }
    }
  }

}

/**
 * The commands [NitroPlayer] answers for on a transcode -- withdrawn when the server cannot start one
 * part-way through, and **granted** when it can, because the wrapped player does not offer them for
 * an unseekable stream and would otherwise veto the feature.
 *
 * `COMMAND_SEEK_TO_DEFAULT_POSITION` is deliberately **not** among them: restarting an item from
 * the top needs no offset and works on a live transcode exactly as it always did.
 *
 * File-private and top-level rather than in a `private companion object`, which is where it started:
 * a companion holding nothing but this compiles to a `NitroPlayer$Companion` class whose only line is
 * its own constructor, measured permanently at 0/1, and a coverage rule over it can only be a floor
 * that cannot pass or a class nothing gates. Kotlin puts a top-level `private val` on `NitroPlayerKt`
 * instead, where the line is the initialiser and runs the first time anything asks about a command.
 */
private val SEEK_COMMANDS = intArrayOf(
  Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
  Player.COMMAND_SEEK_BACK,
  Player.COMMAND_SEEK_FORWARD,
)

/**
 * What [NitroPlayer] needs to know to seek a transcode: which of the three [SeekMethod]s applies to an
 * item, and how to rebuild that item at an offset.
 *
 * An interface with an inert [None] default rather than a constructor parameter every caller must
 * supply, so that every test written before this task compiles and keeps meaning what it meant --
 * `NitroPlayerTest`'s assertions about the six `setMediaItem(s)` overloads stay assertions about those
 * overloads. [None] answers [SeekMethod.InPlace] for everything, which is precisely what a
 * `ForwardingPlayer` did before Task 12 existed.
 *
 * `TranscodeOffsetSupport` is the production implementation.
 */
interface TranscodeSeekSupport {

  fun methodFor(mediaItem: MediaItem, targetPositionMs: Long): SeekMethod

  fun reissue(mediaItem: MediaItem, timeOffsetSeconds: Int): MediaItem

  /** Whether every byte of [mediaItem]'s stream is on the phone, so no server is needed to seek it. */
  fun isWholeOnPhone(mediaItem: MediaItem): Boolean

  /**
   * Makes sure this server's capabilities have been negotiated, if they have not been already.
   *
   * `suspend`, and therefore **not** something [NitroPlayer] can call: a seek runs on the player's
   * application thread and cannot wait for a network round trip. `QueueRepository` calls it, which
   * is both the one place every queue is built and the earliest moment at which the answer
   * can be obtained at all -- credentials have to exist before a stream URL can be built, and a
   * capability query made before the user has signed in cannot succeed.
   *
   * That ordering is the whole reason this is on the interface rather than on the implementation.
   * It was tried in `NitroPlaybackService.onCreate` first, which is *earlier* than signing in: the
   * negotiation could fail, nothing retried it, and the seek bar was then withdrawn for the rest of
   * the session -- correct behaviour for a server that cannot seek a transcode, and a silent
   * removal of the feature for one that can.
   */
  suspend fun refreshIfUnknown()

  /** Seek everything in place and rebuild nothing -- the behaviour before this task. */
  object None : TranscodeSeekSupport {
    override fun methodFor(mediaItem: MediaItem, targetPositionMs: Long) = SeekMethod.InPlace

    override fun reissue(mediaItem: MediaItem, timeOffsetSeconds: Int) = mediaItem

    override fun isWholeOnPhone(mediaItem: MediaItem) = false

    override suspend fun refreshIfUnknown() = Unit
  }
}
