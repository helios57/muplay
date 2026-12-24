package io.github.helios57.nitrosonic.media

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class LastCoverUrlTest {

  private val urls = LastCoverUrl()
  private var made = 0
  private fun make(): String = "url-${++made}"

  @Test
  fun `the same cover keeps its url, so an unchanged state stays equal`() {
    // Every new url carries a new salt. Four of them a second made four different states a second.
    val first = urls.of("server", "al-1", 300, ::make)

    assertThat(urls.of("server", "al-1", 300, ::make)).isEqualTo(first)
    assertThat(made).isEqualTo(1)
  }

  @Test
  fun `another cover, another size and another account each get their own`() {
    val seen = listOf(
      urls.of("server", "al-1", 300, ::make),
      urls.of("server", "al-2", 300, ::make),
      urls.of("server", "al-2", 600, ::make),
      urls.of("other server", "al-2", 600, ::make),
    )

    assertThat(seen).doesNotHaveDuplicates()
  }
}
