package io.github.helios57.nitrosonic.library

import io.github.helios57.nitrosonic.model.Album
import io.github.helios57.nitrosonic.model.Song
import java.util.Locale

/** A song's length: "3:20", "1:02:03". Null when the server did not say, which it does with 0. */
internal fun trackLengthLabel(seconds: Int): String? = when {
  seconds <= 0 -> null
  seconds < SECONDS_PER_HOUR ->
    String.format(Locale.ROOT, "%d:%02d", seconds / SECONDS_PER_MINUTE, seconds % SECONDS_PER_MINUTE)
  else -> String.format(
    Locale.ROOT,
    "%d:%02d:%02d",
    seconds / SECONDS_PER_HOUR,
    seconds % SECONDS_PER_HOUR / SECONDS_PER_MINUTE,
    seconds % SECONDS_PER_MINUTE,
  )
}

/** How long a list of songs plays: "42 min", "1 h 5 min". Null for a list without any lengths. */
internal fun totalLengthLabel(seconds: Int): String? {
  val minutes = (seconds + SECONDS_PER_MINUTE / 2) / SECONDS_PER_MINUTE
  return when {
    seconds <= 0 -> null
    minutes == 0 -> "1 min"
    minutes < MINUTES_PER_HOUR -> "$minutes min"
    minutes % MINUTES_PER_HOUR == 0 -> "${minutes / MINUTES_PER_HOUR} h"
    else -> "${minutes / MINUTES_PER_HOUR} h ${minutes % MINUTES_PER_HOUR} min"
  }
}

/** "12 tracks · 42 min" */
internal fun songsLabel(songs: List<Song>): String =
  joined(trackCountLabel(songs.size), totalLengthLabel(songs.sumOf { it.durationSeconds }))

/** "1997 · 12 tracks · 42 min": what the album says of itself, for a list its songs are not in. */
internal fun albumLabel(album: Album): String = joined(
  album.year?.toString(),
  trackCountLabel(album.songCount),
  totalLengthLabel(album.durationSeconds),
)

/** The parts that are known, on one line. */
internal fun joined(vararg parts: String?): String = parts.filterNotNull().joinToString(" · ")

private const val SECONDS_PER_MINUTE = 60
private const val MINUTES_PER_HOUR = 60
private const val SECONDS_PER_HOUR = 3600
