package io.github.helios57.nitrosonic.library

import io.github.helios57.nitrosonic.model.Song

/**
 * One row of an album's page.
 *
 * @property index the song's place in the whole list, which is what a tap plays from.
 * @property number what is printed beside it: the album's own number for the track, so that an
 *   album with a missing song still says 4 where the sleeve does.
 * @property disc the number to put a heading for above this row, or null for none.
 */
internal data class AlbumTrack(val index: Int, val number: Int, val song: Song, val disc: Int?)

/** The rows of [songs], which are in playing order. Discs are named only when there are several. */
internal fun albumTracks(songs: List<Song>): List<AlbumTrack> {
  val discs = songs.map(::discOf)
  val severalDiscs = discs.distinct().size > 1
  var onDisc = 0
  return songs.mapIndexed { index, song ->
    val first = index == 0 || discs[index - 1] != discs[index]
    onDisc = if (first) 1 else onDisc + 1
    AlbumTrack(
      index = index,
      number = song.trackNumber ?: onDisc,
      song = song,
      disc = discs[index].takeIf { severalDiscs && first },
    )
  }
}

/** A song without a disc number is on the first one, which is also how the mirror sorts it. */
private fun discOf(song: Song): Int = (song.discNumber ?: 1).coerceAtLeast(1)

/**
 * What a row says under its title: the artist, where that is not simply the album's.
 *
 * On a sampler it is the one thing the page did not say, and on every other album it would be the
 * same name twelve times.
 */
internal fun trackArtist(song: Song, albumArtist: String?): String? =
  song.artistName.takeIf { it != albumArtist }

internal fun discLabel(disc: Int): String = "Disc $disc"
