package io.github.helios57.nitrosonic.model

/** How far the back and forward buttons skip in a book, in seconds. */
data class SkipLengths(
  val backSeconds: Int = DEFAULT_SECONDS,
  val forwardSeconds: Int = DEFAULT_SECONDS,
) {
  val backMs: Long get() = backSeconds * 1_000L

  val forwardMs: Long get() = forwardSeconds * 1_000L

  companion object {
    const val DEFAULT_SECONDS = 30

    /** What the player offers. */
    val CHOICES = listOf(10, 15, 30, 45, 60)

    /** A stored value the player does not offer, from a later version or a damaged file. */
    fun choiceOrDefault(seconds: Int?): Int = seconds?.takeIf { it in CHOICES } ?: DEFAULT_SECONDS
  }
}
