package io.github.helios57.nitrosonic.ui.navigation

import androidx.navigation3.runtime.NavKey

/**
 * Opens [screen], once: the row that was tapped takes a second tap too while its list fades out, and
 * Back then went from the album to the same album.
 */
internal fun MutableList<NavKey>.open(screen: NavKey) {
  if (lastOrNull() != screen) add(screen)
}

/**
 * Closes [screen], if it is the one on top.
 *
 * A screen still takes taps while it fades out. A second one on its back arrow used to close the
 * screen under it as well, and there has to be one left: `NavDisplay` throws for an empty stack.
 */
internal fun MutableList<NavKey>.leave(screen: NavKey) {
  if (size > 1 && last() == screen) removeAt(lastIndex)
}
