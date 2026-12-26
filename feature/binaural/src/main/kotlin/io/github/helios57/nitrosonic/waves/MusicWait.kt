package io.github.helios57.nitrosonic.waves

/**
 * Decides when the music has really stopped, from being asked now and then whether any is sounding.
 *
 * One silent moment is not the end: there is a gap between two songs, and a stream that stalls for
 * a second. It has to be quiet for [QUIET_MILLIS] in a row. Music that goes on past [LIMIT_MILLIS]
 * was not something to fall asleep to, and nobody wants tones to start at four in the morning.
 */
internal class MusicWait(private val startedMillis: Long) {

  enum class Answer { WAIT, START, GIVE_UP }

  private var quietSince: Long? = null

  fun ask(sounding: Boolean, nowMillis: Long): Answer {
    if (nowMillis - startedMillis >= LIMIT_MILLIS) return Answer.GIVE_UP
    if (sounding) {
      quietSince = null
      return Answer.WAIT
    }
    val since = quietSince ?: nowMillis.also { quietSince = it }
    return if (nowMillis - since >= QUIET_MILLIS) Answer.START else Answer.WAIT
  }

  companion object {
    const val QUIET_MILLIS = 5_000L
    const val LIMIT_MILLIS = 3 * 60 * 60 * 1_000L
  }
}
