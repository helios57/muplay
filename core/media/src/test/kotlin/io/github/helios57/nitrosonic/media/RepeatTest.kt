package io.github.helios57.nitrosonic.media

import androidx.media3.common.Player
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class RepeatTest {

  @Test
  fun `three taps go through the queue and the track and back to off`() {
    assertThat(generateSequence(Repeat.OFF) { it.next() }.take(4).toList())
      .containsExactly(Repeat.OFF, Repeat.ALL, Repeat.ONE, Repeat.OFF)
  }

  @Test
  fun `each mode is read back as the one that was set`() {
    assertThat(Repeat.entries.map { Repeat.of(it.mode, supported = true) })
      .containsExactlyElementsOf(Repeat.entries)
    assertThat(Repeat.of(Player.REPEAT_MODE_ALL, supported = true)).isEqualTo(Repeat.ALL)
    assertThat(Repeat.of(Player.REPEAT_MODE_ONE, supported = true)).isEqualTo(Repeat.ONE)
  }

  @Test
  fun `a player that cannot repeat has no mode, not the mode off`() {
    assertThat(Repeat.of(Player.REPEAT_MODE_OFF, supported = false)).isNull()
  }

  @Test
  fun `a mode this app has never heard of is off`() {
    assertThat(Repeat.of(99, supported = true)).isEqualTo(Repeat.OFF)
  }
}
