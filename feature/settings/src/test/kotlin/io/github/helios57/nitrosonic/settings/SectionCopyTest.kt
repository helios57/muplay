package io.github.helios57.nitrosonic.settings

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SectionCopyTest {

  @Test
  fun `the button says what it will do next`() {
    assertThat(moreAboutLabel(open = false)).isEqualTo("More about this")
    assertThat(moreAboutLabel(open = true)).isEqualTo("Show less")
  }

  @Test
  fun `a screen reader hears which section the button belongs to`() {
    assertThat(moreAboutDescription("Libraries")).isEqualTo("More about this: Libraries")
    assertThat(moreAboutDescription("Libraries", open = true)).isEqualTo("Show less: Libraries")
  }
}
