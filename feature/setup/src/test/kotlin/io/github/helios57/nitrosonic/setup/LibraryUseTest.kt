package io.github.helios57.nitrosonic.setup

import io.github.helios57.nitrosonic.model.LibraryRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class LibraryUseTest {

  @Test
  fun `a button is named for its library, because every library has the same two`() {
    assertThat(LibraryUse.entries.map { it.description("Songs") })
      .containsExactly("Songs: Music", "Songs: Audiobooks")
  }

  @Test
  fun `leaving a library without an answer is not one of the answers`() {
    assertThat(LibraryUse.entries.map { it.role })
      .containsExactly(LibraryRole.MUSIC, LibraryRole.AUDIOBOOKS)
  }
}
