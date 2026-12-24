package io.github.helios57.nitrosonic.player

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** How big the artwork is: the one part of the player that gives way. */
class PlayerLayoutTest {

  private fun side(height: Int, below: Int = 400) =
    artworkSide(width = 370, height = height, below = below, smallest = 120)

  @Test
  fun `where there is room the artwork is as wide as the screen`() {
    assertThat(side(height = 900)).isEqualTo(370)
    assertThat(side(height = 770)).isEqualTo(370)
  }

  @Test
  fun `on a short screen it takes what the controls leave`() {
    assertThat(side(height = 700)).isEqualTo(300)
    assertThat(side(height = 600)).isEqualTo(200)
  }

  @Test
  fun `it does not shrink to a stamp, the screen scrolls instead`() {
    assertThat(side(height = 500)).isEqualTo(120)
    assertThat(side(height = 300)).isEqualTo(120)
    // On a window narrower than that it is as wide as the window.
    assertThat(artworkSide(width = 90, height = 300, below = 400, smallest = 120)).isEqualTo(90)
  }
}
