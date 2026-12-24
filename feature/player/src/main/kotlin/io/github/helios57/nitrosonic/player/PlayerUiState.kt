package io.github.helios57.nitrosonic.player

import io.github.helios57.nitrosonic.media.PlaybackState
import io.github.helios57.nitrosonic.model.SleepTimerState
import io.github.helios57.nitrosonic.model.SongRating

/**
 * What the player screen renders. A sealed interface, per the constraints, so a `when` over it is
 * exhaustive at every call site.
 *
 * The discriminator between the two states is **`mediaId != null`**, not `isPlaying`: a paused
 * track is still something to render, and a screen that emptied itself on pause would be unusable.
 */
sealed interface PlayerUiState {

  /** Nothing has been queued in this session. The mini player hides; the full screen says so. */
  data object NothingPlaying : PlayerUiState

  /**
   * @property displayPositionMs where the seek bar's thumb goes. **Not always
   *   `playback.positionMs`**: while a finger is on the bar it follows the finger, because
   *   otherwise every position tick drags the thumb back to where playback actually is and the bar
   *   cannot be used at all.
   */
  data class Content(
    val playback: PlaybackState,
    val displayPositionMs: Long,
    val isScrubbing: Boolean,
    /**
     * The listener's thumb on the track that is playing.
     *
     * [SongRating.Neutral] covers both "no thumb" and "this track is not in the mirror yet", which
     * a pair of buttons cannot draw apart anyway.
     */
    val rating: SongRating,
    /**
     * Whether the **last** thumb tap failed to reach the server.
     *
     * A flag rather than silence, because the alternative is worse than it looks: a failed write
     * leaves the mirror untouched, so the thumb simply does not light and the listener reads that
     * as a tap that missed. Cleared by the next successful tap and by a track change.
     */
    val ratingFailed: Boolean,
    val sleepTimer: SleepTimerState,
    /** How far the mini player's skip back goes in a book: the listener's own setting. */
    val skipBackSeconds: Int,
  ) : PlayerUiState
}

/** The library and the artist to open for what is playing, or `null` while one of them is unknown. */
internal val PlaybackState.artistAddress: Pair<Int, String>?
  get() = libraryId?.let { library -> artistId?.let { artist -> library to artist } }

/** Pure mapping — see `PlayerUiStateTest` for why this is a function and not a `ViewModel` method. */
internal fun playerUiState(
  playback: PlaybackState,
  scrubPositionMs: Long?,
  rating: SongRating,
  ratingFailed: Boolean,
  sleepTimer: SleepTimerState,
  skipBackSeconds: Int,
): PlayerUiState =
  if (playback.mediaId == null) {
    PlayerUiState.NothingPlaying
  } else {
    PlayerUiState.Content(
      playback = playback,
      displayPositionMs = displayPosition(scrubPositionMs ?: playback.positionMs, playback.durationMs),
      isScrubbing = scrubPositionMs != null,
      rating = rating,
      ratingFailed = ratingFailed,
      sleepTimer = sleepTimer,
      skipBackSeconds = skipBackSeconds,
    )
  }

/**
 * Where the thumb and the elapsed label go, never past the end of the track.
 *
 * **Found by looking at the screen, which is the only way this one shows up.** An MP3's duration is
 * an estimate read from the container, and the player's own position runs past it at the end of a
 * track: on `muplay37`, against the seeded five-second fixture, the player screen rendered
 * `0:05 / 0:04` for the last moment of every track. Both numbers were "right"; the pair was
 * nonsense, and no assertion in this module was watching the pair.
 *
 * [durationMs] of 0 means *not known yet* rather than *a zero-length track* — `PlaybackConnection`
 * maps `C.TIME_UNSET` to 0 — so clamping to it then would freeze the elapsed label at `0:00` for
 * the whole of a track whose container has not been read. That case takes the lower bound only.
 */
private fun displayPosition(positionMs: Long, durationMs: Long): Long =
  if (durationMs > 0) positionMs.coerceIn(0L, durationMs) else positionMs.coerceAtLeast(0L)

/**
 * `m:ss`, or `h:mm:ss` past an hour. A negative or nonsensical input renders as `0:00` rather than
 * as a negative time: `Player.getDuration()` is `C.TIME_UNSET` (a large negative) until the
 * extractor has read the container, and "-9223372036854:775" on a lock screen is a memorable bug.
 */
internal fun formatDuration(millis: Long): String {
  val totalSeconds = (millis.coerceAtLeast(0L)) / 1000
  val seconds = totalSeconds % 60
  val minutes = (totalSeconds / 60) % 60
  val hours = totalSeconds / 3600
  return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds)
  else "%d:%02d".format(minutes, seconds)
}
