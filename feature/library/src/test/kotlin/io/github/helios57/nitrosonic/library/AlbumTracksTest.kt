package io.github.helios57.nitrosonic.library

import io.github.helios57.nitrosonic.model.Song
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class AlbumTracksTest {

  private fun song(id: String, track: Int?, disc: Int?, artist: String? = "Abba") =
    Song(id, 1, id, "al", "Album", "ar", artist, track, disc, 60, "mp3", null)

  @Test
  fun `a row has the number the sleeve has, also where a track is missing`() {
    val rows = albumTracks(listOf(song("a", 1, 1), song("b", 2, 1), song("d", 4, 1)))

    assertThat(rows.map { it.number }).containsExactly(1, 2, 4)
    assertThat(rows.map { it.index }).containsExactly(0, 1, 2)
  }

  @Test
  fun `an album on one disc does not name it`() {
    assertThat(albumTracks(listOf(song("a", 1, 1), song("b", 2, 1))).map { it.disc })
      .containsOnlyNulls()
    assertThat(albumTracks(emptyList())).isEmpty()
  }

  @Test
  fun `each disc of several is named once, above its first track`() {
    val rows = albumTracks(
      listOf(song("a", 1, 1), song("b", 2, 1), song("c", 1, 2), song("d", 2, 2)),
    )

    assertThat(rows.map { it.disc }).containsExactly(1, null, 2, null)
    // The place in the whole album: what a tap on it plays from.
    assertThat(rows.map { it.index }).containsExactly(0, 1, 2, 3)
  }

  @Test
  fun `tracks without a number are counted, on each disc from one`() {
    val rows = albumTracks(
      listOf(song("a", null, null), song("b", null, null), song("c", null, 2), song("d", null, 2)),
    )

    assertThat(rows.map { it.number }).containsExactly(1, 2, 1, 2)
    // No disc number is the first disc, and so is a zero.
    assertThat(rows.map { it.disc }).containsExactly(1, null, 2, null)
    assertThat(albumTracks(listOf(song("z", 1, 0), song("a", 2, 1))).map { it.disc })
      .containsOnlyNulls()
  }

  @Test
  fun `a track names its artist only where that is not the album's`() {
    assertThat(trackArtist(song("a", 1, 1, artist = "Abba"), albumArtist = "Abba")).isNull()
    assertThat(trackArtist(song("a", 1, 1, artist = "Cher"), albumArtist = "Abba")).isEqualTo("Cher")
    assertThat(trackArtist(song("a", 1, 1, artist = "Cher"), albumArtist = null)).isEqualTo("Cher")
    assertThat(trackArtist(song("a", 1, 1, artist = null), albumArtist = "Abba")).isNull()
  }

  @Test
  fun `a disc is named by its number`() {
    assertThat(discLabel(2)).isEqualTo("Disc 2")
  }
}
