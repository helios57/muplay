package io.github.helios57.nitrosonic.media

import io.github.helios57.nitrosonic.database.entity.SongPlayRow

/** [fetch] is in the order to fetch it, most played first; [drop] is what no longer earns its place. */
data class OftenPlayedPlan(val fetch: List<String>, val drop: List<String>)

/**
 * Which often-played songs stay on the phone.
 *
 * The most played come first, and the most recently played of those played equally often; they are
 * taken in that order for as long as they fit. So the first to go is the least played, and a song
 * too big for what is left does not keep a smaller one out.
 */
object OftenPlayedPolicy {

  /** Once is trying a song and twice may be chance; the third play says it will be back. */
  const val PLAYS_TO_KEEP = 3

  /** Decimal, because the settings screen shows it and Android writes sizes that way: "1.0 GB". */
  const val BUDGET_BYTES: Long = 1_000_000_000L

  /** Never taken from the phone's last free space, and given back when other things need it. */
  const val FREE_RESERVE_BYTES: Long = 1024L * 1024L * 1024L

  /**
   * 320 kbit/s, for a song whose size nobody knows yet. Its real size replaces this after the first
   * download, so a wrong guess costs one download and not one per pass.
   */
  private const val ASSUMED_BYTES_PER_SECOND = 40_000L

  fun plan(songs: List<SongPlayRow>, usableBytes: Long): OftenPlayedPlan {
    val keptBytes = songs.filter { it.kept }.sumOf(::cost)
    var left = minOf(BUDGET_BYTES, keptBytes + usableBytes - FREE_RESERVE_BYTES).coerceAtLeast(0L)
    val keep = songs
      .filter { it.playCount >= PLAYS_TO_KEEP && it.durationSeconds != null }
      .sortedWith(compareByDescending(SongPlayRow::playCount).thenByDescending(SongPlayRow::lastPlayedAtEpochMs))
      .filter { song -> (cost(song) <= left).also { fits -> if (fits) left -= cost(song) } }
    val keepIds = keep.mapTo(HashSet()) { it.songId }
    return OftenPlayedPlan(
      fetch = keep.filterNot { it.kept && it.sizeBytes != null }.map { it.songId },
      drop = songs.filter { it.kept && it.songId !in keepIds }.map { it.songId },
    )
  }

  private fun cost(song: SongPlayRow): Long = when {
    song.inSavedPlaylist -> 0L
    else -> song.sizeBytes ?: ((song.durationSeconds ?: 0) * ASSUMED_BYTES_PER_SECOND)
  }
}
