package io.github.helios57.nitrosonic.model

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class PlaylistFoldersTest {

  private fun listing(path: String, vararg names: String) = PlaylistFolders.listing(
    names.map { Playlist(id = it, name = it, songCount = 1, durationSeconds = 1, coverArtId = null, owner = null) },
    path,
  )

  private fun PlaylistListing.folderNames() = folders.map { it.name }
  private fun PlaylistListing.names() = playlists.map { it.name }

  @Test
  fun `episodes of one series are one folder at the top`() {
    val top = listing("", "Party", "TKKG/185 - Der unsichtbare Dieb", "TKKG/190 - Der eiskalte Clown")

    assertThat(top.folders).containsExactly(PlaylistFolder("TKKG", "TKKG", 2))
    assertThat(top.names()).containsExactly("Party")
  }

  @Test
  fun `inside the folder an episode is called by the rest of its name`() {
    val inside = listing("TKKG", "Party", "TKKG/190 - Clown", "TKKG/185 - Dieb", "TKKG Junior/1", "TKKG")

    assertThat(inside.folders).isEmpty()
    assertThat(inside.names()).containsExactly("190 - Clown", "185 - Dieb")
  }

  @Test
  fun `a folder can hold folders, and its count is of everything beneath it`() {
    val names = arrayOf("Kids/TKKG/1", "Kids/TKKG/2", "Kids/Bibi", "Kids/tiere/a", "Kids/tiere/b")

    assertThat(listing("", *names).folders).containsExactly(PlaylistFolder("Kids", "Kids", 5))
    val kids = listing("Kids", *names)
    assertThat(kids.folders)
      .containsExactly(PlaylistFolder("Kids/tiere", "tiere", 2), PlaylistFolder("Kids/TKKG", "TKKG", 2))
    assertThat(kids.names()).containsExactly("Bibi")
    assertThat(listing("Kids/TKKG", *names).names()).containsExactly("1", "2")
  }

  @Test
  fun `one name with a slash in it is a name and not a folder`() {
    val top = listing("", "AC/DC", "Party")

    assertThat(top.folders).isEmpty()
    assertThat(top.names()).containsExactly("AC/DC", "Party")
  }

  @Test
  fun `a playlist called like the folder stays beside it`() {
    val top = listing("", "TKKG", "TKKG/1", "TKKG/2")

    assertThat(top.folderNames()).containsExactly("TKKG")
    assertThat(top.names()).containsExactly("TKKG")
  }

  @Test
  fun `spaces around a slash and stray slashes change nothing`() {
    val names = arrayOf("TKKG / 1", "/TKKG/2/", " / ")

    assertThat(listing("", *names).folders).containsExactly(PlaylistFolder("TKKG", "TKKG", 2))
    assertThat(listing("", *names).names()).containsExactly(" / ")
    assertThat(listing("TKKG", *names).names()).containsExactly("1", "2")
  }

  /** The other one was deleted while the folder was open. */
  @Test
  fun `the last playlist of a folder is still there when the folder is open`() {
    assertThat(listing("TKKG", "TKKG/1").names()).containsExactly("1")
    assertThat(listing("", "TKKG/1").names()).containsExactly("TKKG/1")
  }
}
