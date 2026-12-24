package io.github.helios57.nitrosonic.ui

import androidx.navigation3.runtime.NavKey
import io.github.helios57.nitrosonic.ui.navigation.AlbumRoute
import io.github.helios57.nitrosonic.ui.navigation.ArtistRoute
import io.github.helios57.nitrosonic.ui.navigation.LibraryRoute
import io.github.helios57.nitrosonic.ui.navigation.leave
import io.github.helios57.nitrosonic.ui.navigation.open
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class BackStackTest {

  @Test
  fun `a second tap on an album does not open it twice, and an album on top of another opens`() {
    val stack = mutableListOf<NavKey>(LibraryRoute)

    stack.open(AlbumRoute("a"))
    stack.open(AlbumRoute("a"))
    assertThat(stack).containsExactly(LibraryRoute, AlbumRoute("a"))

    stack.open(AlbumRoute("b"))
    assertThat(stack).containsExactly(LibraryRoute, AlbumRoute("a"), AlbumRoute("b"))
  }

  @Test
  fun `a second tap on the back arrow does not close the screen under it`() {
    val stack = mutableListOf<NavKey>(LibraryRoute, AlbumRoute("a"), ArtistRoute(1, "b"))

    stack.leave(ArtistRoute(1, "b"))
    stack.leave(ArtistRoute(1, "b"))

    assertThat(stack).containsExactly(LibraryRoute, AlbumRoute("a"))
  }

  @Test
  fun `the last screen stays`() {
    val stack = mutableListOf<NavKey>(LibraryRoute)

    stack.leave(LibraryRoute)

    assertThat(stack).containsExactly(LibraryRoute)
  }
}
