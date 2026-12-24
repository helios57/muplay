package io.github.helios57.nitrosonic.network

import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException

/** The date-times a Subsonic server writes. */
internal object ServerTime {

  /**
   * [text] in milliseconds since 1970, or null when it is not a date-time.
   *
   * Navidrome sends `2026-12-22T01:26:49.847339873Z`; others send an offset, or no zone at all,
   * which is read as UTC. Not `Instant.parse`: that one refuses an offset on Android 13 and older.
   */
  fun epochMs(text: String): Long? =
    parsed { OffsetDateTime.parse(text).toInstant().toEpochMilli() }
      ?: parsed { LocalDateTime.parse(text).toInstant(ZoneOffset.UTC).toEpochMilli() }

  private inline fun parsed(parse: () -> Long): Long? = try {
    parse()
  } catch (_: DateTimeParseException) {
    null
  }
}
