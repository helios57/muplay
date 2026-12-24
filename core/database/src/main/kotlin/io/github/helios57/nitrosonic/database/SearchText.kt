package io.github.helios57.nitrosonic.database

import java.text.Normalizer

/**
 * How a title and a query are made comparable, so that what somebody types finds what the server
 * stored.
 *
 * SQLite cannot do this itself: its `LIKE` and `lower()` fold ASCII only, so "über" did not find
 * "Über" and "bjork" did not find "Björk". The mirror therefore stores each row's text already
 * folded (`searchText` on `songs`, `albums` and `artists`) and a query goes through the same
 * [fold], which leaves SQLite a plain substring comparison.
 *
 * Pure, so the fast tier holds every rule here. Changing one changes what is stored, so it needs a
 * migration that fills the columns again -- see [MIGRATION_10_11].
 */
internal object SearchText {

  /** Lower case, no accents, and one spelling for the characters a phone keyboard varies. */
  fun fold(text: String): String {
    val lower = text.lowercase()
    if (lower.all { it.code < FIRST_NON_ASCII && it != '\'' }) return lower
    return buildString(lower.length) {
      // Apostrophes go before the decomposition, which would split a "´" into a space and an accent.
      for (char in Normalizer.normalize(lower.filterNot(APOSTROPHES::contains), Normalizer.Form.NFKD)) {
        if (Character.getType(char) != Character.NON_SPACING_MARK.toInt()) append(SPELLED_OUT[char] ?: char)
      }
    }
  }

  /**
   * What a row stores: each of [fields] folded, on a line of its own that starts with a space.
   *
   * The leading space is what lets a query ask "does a word start here" with the same substring
   * comparison, and the line end is what tells a hit in the row's own name, always the first
   * field, from one in its artist or album. No word of a query contains either.
   */
  fun of(vararg fields: String?): String =
    fields.joinToString("") { field -> " " + words(field.orEmpty()).joinToString(" ") + "\n" }

  /** The words of [text], folded. */
  fun words(text: String): List<String> = fold(text).split(WHITESPACE).filter(String::isNotEmpty)

  /**
   * The words a row has to contain to match [query], empty when there is nothing to search for.
   *
   * Words of punctuation alone are left out, so a pasted "Artist - Title" and "Simon & Garfunkel"
   * against a stored "Simon and Garfunkel" still match -- unless they are the whole query, because
   * "!!!" is a band. Capped, because each word is another comparison per row and only a pasted
   * paragraph ever has more.
   */
  fun terms(query: String): List<String> {
    val words = words(query).distinct()
    return words.filter { word -> word.any(Char::isLetterOrDigit) }.ifEmpty { words }.take(MAX_TERMS)
  }

  /** Whether [name] has every word of [query] in it. For the few rows no `searchText` is stored for. */
  fun matches(name: String, query: String): Boolean {
    val words = terms(query)
    val folded = fold(name)
    return words.isNotEmpty() && words.all(folded::contains)
  }

  const val MAX_TERMS = 16

  private const val FIRST_NON_ASCII = 0x80

  private val WHITESPACE = Regex("\\s+")

  /** Dropped rather than unified, so "dont", "don't" and "don’t" are one word. */
  private const val APOSTROPHES = "'\u2019\u2018\u02BC\u00B4"

  /** Letters and dashes no decomposition reaches. */
  private val SPELLED_OUT: Map<Char, String> = mapOf(
    'ß' to "ss", 'æ' to "ae", 'œ' to "oe", 'ø' to "o", 'ł' to "l", 'đ' to "d", 'ð' to "d",
    'þ' to "th", 'ı' to "i",
    '\u2010' to "-", '\u2012' to "-", '\u2013' to "-", '\u2014' to "-",
    '\u201C' to "\"", '\u201D' to "\"", '\u201E' to "\"", '«' to "\"", '»' to "\"",
  )
}
