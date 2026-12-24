package io.github.helios57.nitrosonic.media

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Calls [tick] every [periodMs] for as long as [moving] is true, starting at once each time it
 * becomes true. Never returns; cancel the caller.
 *
 * `while (true)` and not `while (isActive)`: `delay` throws when it is cancelled, so the condition
 * could never be false.
 */
internal suspend fun tickWhile(moving: Flow<Boolean>, periodMs: Long, tick: () -> Unit) {
  moving.distinctUntilChanged().collectLatest { isMoving ->
    if (!isMoving) return@collectLatest
    while (true) {
      tick()
      delay(periodMs)
    }
  }
}
