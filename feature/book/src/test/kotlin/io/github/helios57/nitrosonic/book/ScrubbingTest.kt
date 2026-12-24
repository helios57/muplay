package io.github.helios57.nitrosonic.book

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ScrubbingTest {

  @Test
  fun `the slider is as far along as the position is`() {
    assertThat(fractionOf(0L, 4_000L)).isEqualTo(0f)
    assertThat(fractionOf(1_000L, 4_000L)).isEqualTo(0.25f)
    assertThat(fractionOf(4_000L, 4_000L)).isEqualTo(1f)
  }

  @Test
  fun `a position outside its own duration stays on the slider`() {
    // Media3 reports both: past the end on an estimated duration, and below zero with no timeline.
    assertThat(fractionOf(9_000L, 4_000L)).isEqualTo(1f)
    assertThat(fractionOf(-1L, 4_000L)).isEqualTo(0f)
  }

  @Test
  fun `a chapter nobody has measured is at its beginning, not at its end`() {
    assertThat(fractionOf(1_000L, 0L)).isEqualTo(0f)
    assertThat(fractionOf(1_000L, -1L)).isEqualTo(0f)
  }

  @Test
  fun `a fraction names a position, to the second on a very long book`() {
    assertThat(positionAt(0.25f, 4_000L)).isEqualTo(1_000L)
    // Thirty hours. In `Float` arithmetic three eighths of it is rounded to a multiple of 8 ms and
    // a finer fraction is seconds away.
    assertThat(positionAt(0.375f, 108_000_001L)).isEqualTo(40_500_000L)
  }

  @Test
  fun `a drag lands in the chapter it began on`() {
    assertThat(ChapterDrag(chapter = null, durationMs = 6_000L, fraction = 0.5f).positionMs)
      .isEqualTo(3_000L)
  }
}
