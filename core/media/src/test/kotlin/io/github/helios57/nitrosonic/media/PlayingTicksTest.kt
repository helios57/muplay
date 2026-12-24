package io.github.helios57.nitrosonic.media

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayingTicksTest {

  @Test
  fun `the clock is read while music plays for somebody, and not otherwise`() = runTest {
    val moving = MutableStateFlow(false)
    var ticks = 0
    val job = launch { tickWhile(moving, periodMs = 250) { ticks++ } }

    advanceTimeBy(10_000)
    assertThat(ticks).describedAs("ticks while paused").isZero()

    moving.value = true
    runCurrent()
    assertThat(ticks).describedAs("the first tick does not wait a period").isEqualTo(1)
    advanceTimeBy(1_001)
    assertThat(ticks).isEqualTo(5)

    moving.value = false
    advanceTimeBy(10_000)
    assertThat(ticks).describedAs("ticks after the pause").isEqualTo(5)
    job.cancel()
  }
}
