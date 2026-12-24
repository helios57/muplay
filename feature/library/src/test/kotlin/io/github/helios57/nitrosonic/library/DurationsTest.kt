package io.github.helios57.nitrosonic.library

import io.github.helios57.nitrosonic.model.Album
import io.github.helios57.nitrosonic.model.Song
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class DurationsTest {

  private fun song(seconds: Int) =
    Song("s$seconds", 1, "One", null, null, null, null, null, null, seconds, "mp3", null)

  private val album = Album("a1", 1, "Ok Computer", "ar", "Radiohead", null, 12, 3_210)

  @Test
  fun `a track's length reads as a clock, and an unknown one is not a zero`() {
    assertThat(trackLengthLabel(5)).isEqualTo("0:05")
    assertThat(trackLengthLabel(200)).isEqualTo("3:20")
    assertThat(trackLengthLabel(3_599)).isEqualTo("59:59")
    assertThat(trackLengthLabel(3_600)).isEqualTo("1:00:00")
    assertThat(trackLengthLabel(3_723)).isEqualTo("1:02:03")
    assertThat(trackLengthLabel(0)).isNull()
    assertThat(trackLengthLabel(-1)).isNull()
  }

  @Test
  fun `a list's length is in minutes, to the nearest, and in hours from one on`() {
    assertThat(totalLengthLabel(20)).isEqualTo("1 min")
    assertThat(totalLengthLabel(89)).isEqualTo("1 min")
    assertThat(totalLengthLabel(90)).isEqualTo("2 min")
    // Rounded before it is split, or this would be "60 min".
    assertThat(totalLengthLabel(3_570)).isEqualTo("1 h")
    assertThat(totalLengthLabel(3_900)).isEqualTo("1 h 5 min")
    assertThat(totalLengthLabel(7_200)).isEqualTo("2 h")
    assertThat(totalLengthLabel(0)).isNull()
  }

  @Test
  fun `a line under a title has the parts that are known and no others`() {
    assertThat(songsLabel(listOf(song(200), song(100)))).isEqualTo("2 tracks · 5 min")
    assertThat(songsLabel(listOf(song(0)))).isEqualTo("1 track")
    assertThat(albumLabel(album.copy(year = 1997))).isEqualTo("1997 · 12 tracks · 54 min")
    assertThat(albumLabel(album)).isEqualTo("12 tracks · 54 min")
  }
}
