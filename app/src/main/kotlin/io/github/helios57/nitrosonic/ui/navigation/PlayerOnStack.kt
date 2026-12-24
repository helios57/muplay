package io.github.helios57.nitrosonic.ui.navigation

import androidx.navigation3.runtime.NavKey

/**
 * Shows [player], the one for what is playing, as the top of this back stack.
 *
 * Goes back to a player that is on it already. The queue is opened from the player and has the mini
 * player under it, so opening another one gave player, queue, player, and Back went through all of
 * them; each round added two more.
 */
internal fun MutableList<NavKey>.showPlayer(player: NavKey) {
  val open = indexOfFirst { it == PlayerRoute || it == BookPlayerRoute }
  if (open < 0) {
    add(player)
    return
  }
  while (lastIndex > open) removeAt(lastIndex)
  // What is playing may have changed from music to a book since that one was opened.
  if (this[open] != player) this[open] = player
}

/**
 * Goes from the player to [screen], the album or the artist of what is playing.
 *
 * The player goes down for it: it was pulled up over a screen, and is one tap away in the bar under
 * the album. A [screen] that is on the stack already moves to its top. Most songs are started from
 * their own album, and the same one twice is two steps back out of one place.
 */
internal fun MutableList<NavKey>.openFromPlayer(screen: NavKey) {
  if (lastOrNull() == PlayerRoute) removeAt(lastIndex)
  remove(screen)
  add(screen)
}
