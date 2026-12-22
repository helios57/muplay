package io.github.helios57.muplay.ui

import androidx.navigation3.runtime.NavKey
import io.github.helios57.muplay.ui.navigation.BookPlayerRoute
import io.github.helios57.muplay.ui.navigation.LibraryRoute
import io.github.helios57.muplay.ui.navigation.PlayerRoute
import io.github.helios57.muplay.ui.navigation.QueueRoute
import io.github.helios57.muplay.ui.navigation.showPlayer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class PlayerOnStackTest {

  private fun after(vararg stack: NavKey, player: NavKey): List<NavKey> =
    stack.toMutableList().apply { showPlayer(player) }

  @Test
  fun `the player opens on top of where the listener is`() {
    assertThat(after(LibraryRoute, player = PlayerRoute)).containsExactly(LibraryRoute, PlayerRoute)
  }

  @Test
  fun `from the queue it is the player the queue was opened from`() {
    assertThat(after(LibraryRoute, PlayerRoute, QueueRoute, player = PlayerRoute))
      .containsExactly(LibraryRoute, PlayerRoute)
  }

  @Test
  fun `and it is the one for what is playing now`() {
    assertThat(after(LibraryRoute, PlayerRoute, QueueRoute, player = BookPlayerRoute))
      .containsExactly(LibraryRoute, BookPlayerRoute)
    assertThat(after(LibraryRoute, BookPlayerRoute, player = PlayerRoute))
      .containsExactly(LibraryRoute, PlayerRoute)
  }
}
