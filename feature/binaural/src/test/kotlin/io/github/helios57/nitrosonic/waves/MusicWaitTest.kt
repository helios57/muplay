package io.github.helios57.nitrosonic.waves

import io.github.helios57.nitrosonic.waves.MusicWait.Answer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class MusicWaitTest {

  private val wait = MusicWait(startedMillis = 1_000)

  @Test
  fun `it begins once the music has been quiet for five seconds`() {
    assertThat(wait.ask(sounding = true, nowMillis = 60_000)).isEqualTo(Answer.WAIT)
    assertThat(wait.ask(sounding = false, nowMillis = 61_000)).isEqualTo(Answer.WAIT)
    assertThat(wait.ask(sounding = false, nowMillis = 65_999)).isEqualTo(Answer.WAIT)
    assertThat(wait.ask(sounding = false, nowMillis = 66_000)).isEqualTo(Answer.START)
  }

  @Test
  fun `the gap between two songs is not the end`() {
    wait.ask(sounding = false, nowMillis = 10_000)
    wait.ask(sounding = true, nowMillis = 14_000)

    assertThat(wait.ask(sounding = false, nowMillis = 15_500)).isEqualTo(Answer.WAIT)
    assertThat(wait.ask(sounding = false, nowMillis = 20_500)).isEqualTo(Answer.START)
  }

  @Test
  fun `music that plays for hours is given up on`() {
    assertThat(wait.ask(sounding = true, nowMillis = 1_000 + MusicWait.LIMIT_MILLIS)).isEqualTo(Answer.GIVE_UP)
  }
}
