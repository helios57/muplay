package io.github.helios57.nitrosonic.media

import io.github.helios57.nitrosonic.model.StopMark
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ChapterStopTest {

  private val ends = listOf(
    StopMark("one", 4_000L),
    StopMark("one", 9_000L),
    StopMark("two", 6_000L),
  )

  @Test
  fun `the nearest end ahead in the file being heard`() {
    assertThat(ends.nextStop("one", 0L)).isEqualTo(StopMark("one", 4_000L))
    assertThat(ends.nextStop("one", 4_100L)).isEqualTo(StopMark("one", 9_000L))
    assertThat(ends.nextStop("two", 4_100L)).isEqualTo(StopMark("two", 6_000L))
  }

  @Test
  fun `standing on an end means the next chapter, not a timer that fires at once`() {
    assertThat(ends.nextStop("one", 4_000L)).isEqualTo(StopMark("one", 9_000L))
  }

  @Test
  fun `no end ahead, another file, or nothing loaded has no stop`() {
    assertThat(ends.nextStop("one", 9_000L)).isNull()
    assertThat(ends.nextStop("song", 0L)).isNull()
    assertThat(ends.nextStop(null, 0L)).isNull()
  }
}
