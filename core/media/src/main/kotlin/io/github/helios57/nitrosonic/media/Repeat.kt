package io.github.helios57.nitrosonic.media

import androidx.media3.common.Player

/** What happens when a track, or the queue, comes to its end. */
enum class Repeat(
  /** Media3's `Player.REPEAT_MODE_*` for it. */
  val mode: Int,
) {
  OFF(Player.REPEAT_MODE_OFF),

  /** The whole queue, again from the top. */
  ALL(Player.REPEAT_MODE_ALL),

  /** The track that is playing. Skipping still goes to the next one. */
  ONE(Player.REPEAT_MODE_ONE),
  ;

  /** What one more tap on the repeat button means: off, the queue, this track, off. */
  fun next(): Repeat = entries[(ordinal + 1) % entries.size]

  companion object {
    /**
     * [mode] as this app says it, or `null` when the player cannot repeat at all.
     */
    fun of(mode: Int, supported: Boolean): Repeat? =
      if (supported) entries.firstOrNull { it.mode == mode } ?: OFF else null
  }
}
