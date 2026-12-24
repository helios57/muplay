package io.github.helios57.nitrosonic.ui

import androidx.navigation3.runtime.NavKey
import io.github.helios57.nitrosonic.ui.navigation.AlbumRoute
import io.github.helios57.nitrosonic.ui.navigation.BookPlayerRoute
import io.github.helios57.nitrosonic.ui.navigation.LibraryRoute
import io.github.helios57.nitrosonic.ui.navigation.PlayerRoute
import io.github.helios57.nitrosonic.ui.navigation.QueueRoute
import io.github.helios57.nitrosonic.ui.navigation.openFromPlayer
import io.github.helios57.nitrosonic.ui.navigation.showPlayer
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

  private fun opened(vararg stack: NavKey, album: String): List<NavKey> =
    stack.toMutableList().apply { openFromPlayer(AlbumRoute(album)) }

  @Test
  fun `an album opened from the player takes the player's place`() {
    assertThat(opened(LibraryRoute, PlayerRoute, album = "a")).containsExactly(LibraryRoute, AlbumRoute("a"))
  }

  @Test
  fun `the album the song was started from is not opened a second time`() {
    assertThat(opened(LibraryRoute, AlbumRoute("a"), PlayerRoute, album = "a"))
      .containsExactly(LibraryRoute, AlbumRoute("a"))
    assertThat(opened(LibraryRoute, AlbumRoute("a"), AlbumRoute("b"), PlayerRoute, album = "a"))
      .containsExactly(LibraryRoute, AlbumRoute("b"), AlbumRoute("a"))
  }

  /** The player still takes taps while it fades out, with the album on top of the stack already. */
  @Test
  fun `a second quick tap closes nothing under the album`() {
    assertThat(opened(LibraryRoute, AlbumRoute("b"), AlbumRoute("a"), album = "a"))
      .containsExactly(LibraryRoute, AlbumRoute("b"), AlbumRoute("a"))
  }
}
