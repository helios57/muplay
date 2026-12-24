package io.github.helios57.nitrosonic.media

import java.time.Clock

/**
 * The smart rewind for a book that stayed loaded while it was paused.
 *
 * [AudiobookResumePolicy] answers when a queue is *set*, which covers opening the app the next
 * morning. It never ran for the ordinary case: pause, put the phone down, press play on the headset
 * an hour later. That resumed mid-word, with [SmartRewind]'s table sitting unused.
 *
 * One per player, on the player's thread.
 */
class PauseRewind(private val clock: Clock) {

  private var pausedAtEpochMs: Long? = null

  fun paused() {
    pausedAtEpochMs = clock.millis()
  }

  /** The listener chose a place, or something else is playing: resume exactly there. */
  fun forget() {
    pausedAtEpochMs = null
  }

  /** Where to resume from [positionMs], or `null` to carry on from it. Answers once per pause. */
  fun resumeFrom(isBook: Boolean, positionMs: Long): Long? {
    val since = pausedAtEpochMs ?: return null
    forget()
    if (!isBook) return null
    return SmartRewind.resumePositionMs(positionMs, clock.millis() - since)
      .takeIf { it < positionMs }
  }
}
