package io.github.helios57.nitrosonic.media

import io.github.helios57.nitrosonic.database.entity.SongPlayRow
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class OftenPlayedPolicyTest {

  private val plenty = 100 * RESERVE

  private fun song(
    id: String,
    plays: Int = 3,
    lastPlayed: Long = 0,
    durationSeconds: Int? = 200,
    kept: Boolean = false,
    sizeBytes: Long? = null,
    inSavedPlaylist: Boolean = false,
  ) = SongPlayRow(id, plays, lastPlayed, kept, sizeBytes, durationSeconds, inSavedPlaylist)

  private fun kept(id: String, plays: Int = 3, lastPlayed: Long = 0, sizeBytes: Long = 5 * MIB) =
    song(id, plays, lastPlayed, kept = true, sizeBytes = sizeBytes)

  @Test
  fun `the third play is what makes a song worth keeping`() {
    val plan = OftenPlayedPolicy.plan(listOf(song("two", plays = 2), song("three", plays = 3)), plenty)

    assertThat(plan).isEqualTo(OftenPlayedPlan(fetch = listOf("three"), drop = emptyList()))
  }

  @Test
  fun `the most played is fetched first, then the most recently played`() {
    val songs = listOf(
      song("old", plays = 4, lastPlayed = 1),
      song("recent", plays = 4, lastPlayed = 2),
      song("most", plays = 9, lastPlayed = 0),
    )

    assertThat(OftenPlayedPolicy.plan(songs, plenty).fetch).containsExactly("most", "recent", "old")
  }

  @Test
  fun `a song that is whole is not fetched again, one that stopped half-way is`() {
    val songs = listOf(kept("whole"), song("half", kept = true))

    assertThat(OftenPlayedPolicy.plan(songs, plenty))
      .isEqualTo(OftenPlayedPlan(fetch = listOf("half"), drop = emptyList()))
  }

  @Test
  fun `over the budget the least played goes, and of those the longest unplayed`() {
    val songs = listOf(
      kept("favourite", plays = 20, lastPlayed = 1, sizeBytes = BUDGET / 2),
      kept("stale", plays = 3, lastPlayed = 1, sizeBytes = BUDGET / 2),
      song("new", plays = 3, lastPlayed = 2, sizeBytes = BUDGET / 2),
    )

    assertThat(OftenPlayedPolicy.plan(songs, plenty))
      .isEqualTo(OftenPlayedPlan(fetch = listOf("new"), drop = listOf("stale")))
  }

  @Test
  fun `a song bigger than what is left does not keep a smaller one out`() {
    val songs = listOf(
      kept("first", plays = 9, sizeBytes = BUDGET - 10 * MIB),
      song("a two hour set", plays = 8, sizeBytes = 200 * MIB),
      song("a song", plays = 7, sizeBytes = 5 * MIB),
    )

    assertThat(OftenPlayedPolicy.plan(songs, plenty))
      .isEqualTo(OftenPlayedPlan(fetch = listOf("a song"), drop = emptyList()))
  }

  @Test
  fun `a song whose size turned out not to fit is not fetched over and over`() {
    val guessed = song("mix", durationSeconds = 7_200)
    assertThat(OftenPlayedPolicy.plan(listOf(guessed), plenty).fetch).containsExactly("mix")

    val measured = guessed.copy(kept = true, sizeBytes = 2 * BUDGET)
    assertThat(OftenPlayedPolicy.plan(listOf(measured), plenty).drop).containsExactly("mix")
    val dropped = measured.copy(kept = false)
    assertThat(OftenPlayedPolicy.plan(listOf(dropped), plenty))
      .isEqualTo(OftenPlayedPlan(fetch = emptyList(), drop = emptyList()))
  }

  @Test
  fun `the last free space on the phone is left alone`() {
    val songs = listOf(song("new", sizeBytes = 5 * MIB))

    assertThat(OftenPlayedPolicy.plan(songs, RESERVE + 4 * MIB).fetch).isEmpty()
    assertThat(OftenPlayedPolicy.plan(songs, RESERVE + 5 * MIB).fetch).containsExactly("new")
  }

  @Test
  fun `a phone that fills up gets its space back, least played first, and then it settles`() {
    val songs = listOf(kept("much", plays = 9), kept("little", plays = 3))
    val full = RESERVE - 3 * MIB

    val plan = OftenPlayedPolicy.plan(songs, full)
    assertThat(plan).isEqualTo(OftenPlayedPlan(fetch = emptyList(), drop = listOf("little")))

    // Dropping it freed its bytes. It must not now look as if it fitted.
    val after = songs.map { if (it.songId == "little") it.copy(kept = false) else it }
    assertThat(OftenPlayedPolicy.plan(after, full + 5 * MIB))
      .isEqualTo(OftenPlayedPlan(fetch = emptyList(), drop = emptyList()))
  }

  @Test
  fun `a song a saved playlist holds anyway costs nothing`() {
    val songs = listOf(
      kept("saved", plays = 9, sizeBytes = BUDGET).copy(inSavedPlaylist = true),
      kept("other", plays = 3, sizeBytes = BUDGET),
    )

    assertThat(OftenPlayedPolicy.plan(songs, plenty).drop).isEmpty()
  }

  @Test
  fun `a song the library no longer has as music is dropped however often it was played`() {
    val songs = listOf(
      kept("gone", plays = 50).copy(durationSeconds = null),
      song("a chapter", plays = 50, durationSeconds = null),
    )

    assertThat(OftenPlayedPolicy.plan(songs, plenty))
      .isEqualTo(OftenPlayedPlan(fetch = emptyList(), drop = listOf("gone")))
  }

  private companion object {
    const val MIB = 1024L * 1024L
    const val BUDGET = OftenPlayedPolicy.BUDGET_BYTES
    const val RESERVE = OftenPlayedPolicy.FREE_RESERVE_BYTES
  }
}
