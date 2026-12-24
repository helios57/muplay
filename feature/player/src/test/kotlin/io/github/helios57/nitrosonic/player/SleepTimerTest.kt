package io.github.helios57.nitrosonic.player

import io.github.helios57.nitrosonic.media.PlaybackState
import io.github.helios57.nitrosonic.media.QueueItem
import io.github.helios57.nitrosonic.media.QueueSnapshot
import io.github.helios57.nitrosonic.media.SleepTimerController
import io.github.helios57.nitrosonic.model.SleepTimerRequest
import io.github.helios57.nitrosonic.model.SleepTimerState
import io.github.helios57.nitrosonic.model.StopMark
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** What the moon on the music player offers and says. */
class SleepTimerTest {

  private fun running(remainingMs: Long) =
    SleepTimerState.Running(remainingMs, untilEndOfChapter = false, isFading = false)

  // ---- the menu -----------------------------------------------------------------------------------

  @Test
  fun `a timer that is off offers its lengths and the end of the song`() {
    val choices = sleepTimerChoices(SleepTimerState.Off, canStopWithTheSong = true)

    assertThat(choices.map { it.label }).containsExactly(
      "5 minutes", "10 minutes", "15 minutes", "30 minutes", "45 minutes", "60 minutes", "End of this song",
    )
    assertThat(choices.filterIsInstance<SleepTimerChoice.After>().map { it.millis })
      .isEqualTo(SleepTimerController.PRESETS)
  }

  @Test
  fun `a timer that runs offers more time and an end to it first`() {
    val choices = sleepTimerChoices(running(60_000L), canStopWithTheSong = true)

    assertThat(choices.take(2)).containsExactly(SleepTimerChoice.More, SleepTimerChoice.Off)
    assertThat(choices.take(2).map { it.label }).containsExactly("5 more minutes", "Turn off")
    assertThat(choices.drop(2)).isEqualTo(sleepTimerChoices(SleepTimerState.Off, canStopWithTheSong = true))
  }

  @Test
  fun `a song whose end is not known is not offered as one`() {
    assertThat(sleepTimerChoices(SleepTimerState.Off, canStopWithTheSong = false))
      .doesNotContain(SleepTimerChoice.EndOfSong)
      .hasSize(SleepTimerController.PRESETS.size)
  }

  // ---- what is left -------------------------------------------------------------------------------

  @Test
  fun `the time that is left stands in minutes, and in seconds at the very end`() {
    assertThat(sleepTimerLeft(running(45 * 60_000L))).isEqualTo("45 min")
    // Rounded up: a timer for five minutes has not lost one after its first second.
    assertThat(sleepTimerLeft(running(4 * 60_000L + 1L))).isEqualTo("5 min")
    assertThat(sleepTimerLeft(running(60_000L))).isEqualTo("1 min")
    assertThat(sleepTimerLeft(running(59_900L))).isEqualTo("60 s")
    assertThat(sleepTimerLeft(running(900L))).isEqualTo("1 s")
    assertThat(sleepTimerLeft(SleepTimerState.Off)).isNull()
  }

  /** A screen reader reads a state again each time it changes, so this one does not count seconds. */
  @Test
  fun `the time that is left is spoken by the minute`() {
    assertThat(sleepTimerSpeech(running(45 * 60_000L))).isEqualTo("45 min left")
    assertThat(sleepTimerSpeech(running(59_900L))).isEqualTo("less than a minute left")
    assertThat(sleepTimerSpeech(running(12_000L))).isEqualTo("less than a minute left")
    assertThat(sleepTimerSpeech(SleepTimerState.Off)).isNull()
  }

  // ---- the end of this song -----------------------------------------------------------------------

  private val queue = QueueSnapshot(
    items = listOf(
      QueueItem("a", "A", null, durationMs = 200_000L),
      QueueItem("b", "B", null, durationMs = 100_000L),
      QueueItem("c", "C", null),
    ),
    currentIndex = 0,
  )

  private fun playing(mediaId: String?, durationMs: Long) =
    PlaybackState.NOTHING_PLAYING.copy(mediaId = mediaId, durationMs = durationMs)

  /**
   * A little before the end, because the timer looks four times a second: a song that repeats would
   * be back at its beginning before the timer had seen it end.
   */
  @Test
  fun `the end of the song is just before it ends`() {
    val request = endOfSong(playing("a", durationMs = 200_700L), queue)!!

    assertThat(request.mediaId).isEqualTo("a")
    assertThat(request.positionMs).isEqualTo(200_200L)
    assertThat(200_700L - request.positionMs).isGreaterThanOrEqualTo(2 * SleepTimerController.TICK_MS)
  }

  /** So that skipping a song moves the timer to the end of the next one instead of firing at once. */
  @Test
  fun `the ends of the other songs go along, as far as they are known`() {
    val request = endOfSong(playing("a", durationMs = 200_700L), queue)!!

    assertThat(request.chapterEnds).containsExactly(StopMark("a", 200_200L), StopMark("b", 99_500L))
  }

  @Test
  fun `a song of unknown length has no end to stop at`() {
    assertThat(endOfSong(playing("a", durationMs = 0L), queue)).isNull()
    assertThat(endOfSong(playing(null, durationMs = 5_000L), queue)).isNull()
  }
}
