package io.github.helios57.nitrosonic.book

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ListeningTimeTest {

  @Test
  fun `what is left is counted in the listener's time, not in the book's`() {
    // Slower than one as well as faster: dividing the wrong way round passes at 1.0 alone.
    assertThat(listeningMs(3_600_000L, 1.0f)).isEqualTo(3_600_000L)
    assertThat(listeningMs(3_600_000L, 2.0f)).isEqualTo(1_800_000L)
    assertThat(listeningMs(3_600_000L, 0.5f)).isEqualTo(7_200_000L)
  }

  @Test
  fun `a speed the player cannot have does not reach the division`() {
    // A player with nothing loaded has reported 0, and `x / 0` is a time left of centuries.
    assertThat(listeningMs(3_600_000L, 0f)).isEqualTo(listeningMs(3_600_000L, 0.5f))
    assertThat(listeningMs(3_600_000L, Float.NaN)).isEqualTo(3_600_000L)
  }
}
