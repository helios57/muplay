package io.github.helios57.nitrosonic.model

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SkipLengthsTest {

  @Test
  fun `the two directions are separate and count in milliseconds`() {
    val lengths = SkipLengths(backSeconds = 15, forwardSeconds = 45)

    assertThat(lengths.backMs).isEqualTo(15_000L)
    assertThat(lengths.forwardMs).isEqualTo(45_000L)
  }

  @Test
  fun `a listener who never chose gets thirty seconds, which the player offers`() {
    assertThat(SkipLengths()).isEqualTo(SkipLengths(30, 30))
    assertThat(SkipLengths.CHOICES).contains(SkipLengths.DEFAULT_SECONDS)
  }

  @Test
  fun `a stored length the player does not offer falls back to the default`() {
    assertThat(SkipLengths.choiceOrDefault(10)).isEqualTo(10)
    assertThat(SkipLengths.choiceOrDefault(null)).isEqualTo(30)
    // Zero is the one that hurts: a button that does nothing.
    assertThat(SkipLengths.choiceOrDefault(0)).isEqualTo(30)
    assertThat(SkipLengths.choiceOrDefault(-15)).isEqualTo(30)
  }
}
