package io.github.helios57.nitrosonic.book

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class PlayerLayoutTest {

  @Test
  fun `the header stays put on a tall screen and scrolls away on a short one`() {
    assertThat(pinsHeader(heightDp = 760f, fontScale = 1f)).isTrue
    assertThat(pinsHeader(heightDp = 620f, fontScale = 1f)).isTrue
    assertThat(pinsHeader(heightDp = 619f, fontScale = 1f)).isFalse
    // A phone held sideways.
    assertThat(pinsHeader(heightDp = 360f, fontScale = 1f)).isFalse
  }

  @Test
  fun `large text needs a taller screen, and small text does not need a shorter one`() {
    assertThat(pinsHeader(heightDp = 760f, fontScale = 1.5f)).isFalse
    assertThat(pinsHeader(heightDp = 960f, fontScale = 1.5f)).isTrue
    assertThat(pinsHeader(heightDp = 600f, fontScale = 0.85f)).isFalse
  }

  @Test
  fun `the chapters are found from the end of the list, whatever stands above them`() {
    // The same chapter with three rows above the chapters, and with eight.
    assertThat(chapterItemIndex(totalItems = 23, chapterCount = 20, chapterNumber = 1)).isEqualTo(3)
    assertThat(chapterItemIndex(totalItems = 28, chapterCount = 20, chapterNumber = 1)).isEqualTo(8)
    assertThat(chapterItemIndex(totalItems = 28, chapterCount = 20, chapterNumber = 20)).isEqualTo(27)
  }

  @Test
  fun `no chapter is known, and the list is asked for no row before its first`() {
    assertThat(chapterItemIndex(totalItems = 0, chapterCount = 0, chapterNumber = 0)).isZero
  }
}
