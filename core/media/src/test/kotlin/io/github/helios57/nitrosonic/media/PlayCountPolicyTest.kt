package io.github.helios57.nitrosonic.media

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class PlayCountPolicyTest {

  @Test
  fun `half of an ordinary song is enough`() {
    assertThat(PlayCountPolicy.enoughMs(200_000)).isEqualTo(100_000)
  }

  @Test
  fun `four minutes are enough however long the track is`() {
    assertThat(PlayCountPolicy.enoughMs(8 * 60_000L)).isEqualTo(4 * 60_000L)
    assertThat(PlayCountPolicy.enoughMs(3 * 60 * 60_000L)).isEqualTo(4 * 60_000L)
  }

  @Test
  fun `a track of unknown length needs four minutes and not none`() {
    // `Child.duration` arrives as 0 from a server that left it out.
    assertThat(PlayCountPolicy.enoughMs(0)).isEqualTo(4 * 60_000L)
    assertThat(PlayCountPolicy.enoughMs(null)).isEqualTo(4 * 60_000L)
  }

  @Test
  fun `going back to the start is another play, going back a little is not`() {
    assertThat(PlayCountPolicy.isAnotherPlay(0)).isTrue
    assertThat(PlayCountPolicy.isAnotherPlay(9_999)).isTrue
    assertThat(PlayCountPolicy.isAnotherPlay(10_000)).isFalse
  }
}
