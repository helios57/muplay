package io.github.helios57.nitrosonic.media

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps [ProgressWriter] from undoing what the listener just decided about a book.
 *
 * "Mark as finished", "Mark as not started" and "Start over" change `media_progress` while the same
 * book may be loaded in the player, and the writer records where the player stands: on a pause, on
 * a tick, on a transition. One of those writes always landed after the listener's change, so a
 * finished book was unfinished again within five seconds and a cleared one was back at its old
 * place.
 *
 * So a change is made inside [holding], under the same lock every write takes, and from then on
 * nothing is written for those files until one of them is **heard** again ([release]). Being loaded
 * is not being heard: a paused player says nothing about what the listener wants.
 */
@Singleton
class ProgressGate @Inject constructor() {

  private val lock = Mutex()

  private val held: MutableSet<String> = ConcurrentHashMap.newKeySet()

  suspend fun holding(mediaIds: Collection<String>, change: suspend () -> Unit) = lock.withLock {
    held += mediaIds
    change()
  }

  /** Runs [write] unless [mediaId] is held. A write that was already waiting is dropped too. */
  internal suspend fun writing(mediaId: String, write: suspend () -> Unit) = lock.withLock {
    if (mediaId !in held) write()
  }

  internal fun release(mediaId: String) {
    held -= mediaId
  }
}
