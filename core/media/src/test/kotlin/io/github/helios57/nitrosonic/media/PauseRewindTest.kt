package io.github.helios57.nitrosonic.media

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class PauseRewindTest {

  private var nowMs = NOW
  private val clock = object : Clock() {
    override fun instant(): Instant = Instant.ofEpochMilli(nowMs)
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId?): Clock = this
  }
  private val subject = PauseRewind(clock)

  @Test
  fun `a book paused for an hour resumes ten seconds earlier`() {
    subject.paused()
    nowMs = NOW + SmartRewind.AWAY_MEDIUM_MS

    assertThat(subject.resumeFrom(isBook = true, positionMs = 60_000L)).isEqualTo(50_000L)
  }

  @Test
  fun `a pause to answer a question moves nothing`() {
    subject.paused()
    nowMs = NOW + SmartRewind.AWAY_NONE_MS - 1

    assertThat(subject.resumeFrom(isBook = true, positionMs = 60_000L)).isNull()
  }

  @Test
  fun `music never rewinds`() {
    subject.paused()
    nowMs = NOW + SmartRewind.AWAY_LONG_MS

    assertThat(subject.resumeFrom(isBook = false, positionMs = 60_000L)).isNull()
  }

  @Test
  fun `one pause is worth one rewind, however often play arrives`() {
    subject.paused()
    nowMs = NOW + SmartRewind.AWAY_MEDIUM_MS

    assertThat(subject.resumeFrom(isBook = true, positionMs = 60_000L)).isNotNull
    assertThat(subject.resumeFrom(isBook = true, positionMs = 50_000L)).isNull()
  }

  @Test
  fun `a place picked while paused is where it resumes`() {
    subject.paused()
    nowMs = NOW + SmartRewind.AWAY_LONG_MS
    subject.forget()

    assertThat(subject.resumeFrom(isBook = true, positionMs = 60_000L)).isNull()
  }

  @Test
  fun `a book that was never paused here has nothing to rewind`() {
    assertThat(subject.resumeFrom(isBook = true, positionMs = 60_000L)).isNull()
  }

  @Test
  fun `the start of a file is as far back as it goes`() {
    subject.paused()
    nowMs = NOW + SmartRewind.AWAY_LONG_MS

    assertThat(subject.resumeFrom(isBook = true, positionMs = 4_000L)).isEqualTo(0L)
    subject.paused()
    nowMs += SmartRewind.AWAY_LONG_MS
    // Already there: no seek, which would only restart the buffer.
    assertThat(subject.resumeFrom(isBook = true, positionMs = 0L)).isNull()
  }

  private companion object {
    const val NOW = 1_700_000_000_000L
  }
}
