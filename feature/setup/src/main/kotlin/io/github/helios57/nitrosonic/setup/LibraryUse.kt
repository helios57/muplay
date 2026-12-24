package io.github.helios57.nitrosonic.setup

import io.github.helios57.nitrosonic.model.LibraryRole

/**
 * The two answers to "What is each library for?". Not [LibraryRole] itself, whose third value is
 * the question still being open.
 */
internal enum class LibraryUse(val role: LibraryRole, val label: String) {
  Music(LibraryRole.MUSIC, "Music"),
  Audiobooks(LibraryRole.AUDIOBOOKS, "Audiobooks"),
  ;

  /** Which library, then what it would hold: every library has the same two buttons. */
  fun description(libraryName: String): String = "$libraryName: $label"
}
