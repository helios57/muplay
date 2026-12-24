package io.github.helios57.nitrosonic.settings

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class OftenPlayedCopyTest {

  @Test
  fun `the space used is said in songs and size`() {
    assertThat(oftenPlayedUsage(12, "84 MB")).isEqualTo("12 songs on this phone, 84 MB")
    assertThat(oftenPlayedUsage(1, "7 MB")).isEqualTo("1 song on this phone, 7 MB")
  }

  @Test
  fun `nothing kept is said as that and not as zero bytes`() {
    assertThat(oftenPlayedUsage(0, "0 B")).isEqualTo(OFTEN_PLAYED_NONE)
  }

  @Test
  fun `the explanation names the limit and what it will not download over`() {
    assertThat(oftenPlayedExplanation("1.1 GB")).contains("up to 1.1 GB", "metered connection")
  }
}
