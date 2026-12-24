package io.github.helios57.nitrosonic.database

import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery

/**
 * The one search query, for each of the three mirrored tables.
 *
 * Built rather than written as three `@Query` strings because how many words there are to match is
 * only known when the query is typed. Everything a user typed is a **bound argument**; only the
 * table names and the numbering below are text.
 *
 * `instr` and not `LIKE`: both sides are folded by [SearchText] already, so a plain substring
 * comparison is all that is left to do, `%` and `_` need no escaping because they mean nothing to
 * it, and it is the cheaper of the two over a large library.
 */
internal object MirrorSearch {

  fun songs(libraryId: Int, query: String, limit: Int, namedOnly: Boolean = false): SupportSQLiteQuery? =
    build("songs", "sortTitle", libraryId, query, limit, namedOnly)

  fun albums(libraryId: Int, query: String, limit: Int, namedOnly: Boolean = false): SupportSQLiteQuery? =
    build("albums", "sortName", libraryId, query, limit, namedOnly)

  fun artists(libraryId: Int, query: String, limit: Int): SupportSQLiteQuery? =
    build("artists", "sortName", libraryId, query, limit, namedOnly = false)

  /**
   * Every row of [table] that contains every word of [query] somewhere, best first, or `null` when
   * the query holds no word at all -- which would otherwise match the whole library.
   *
   * The order is what makes a short query usable: the row called exactly that, then the rows whose
   * name starts with it, then by how much of it is in the name at all -- a word that starts a word
   * there before one in the middle of one, and both before one that is only in the artist or the
   * album. [sortColumn] settles the rest, and the limit is applied after all of it.
   *
   * @param namedOnly leaves out a row none of whose own name matched, so that an artist's name
   *   finds the artist and not each of their songs as well.
   */
  private fun build(
    table: String,
    sortColumn: String,
    libraryId: Int,
    query: String,
    limit: Int,
    namedOnly: Boolean,
  ): SupportSQLiteQuery? {
    val terms = SearchText.terms(query)
    if (terms.isEmpty()) return null
    val parameters = terms.indices.map { "?${it + FIRST_TERM}" }
    val matches = parameters.joinToString(" AND ") { "instr(searchText, $it) > 0" }
    val named = if (namedOnly) parameters.joinToString(" OR ", " AND (", ")") { inName(it) } else ""
    val distance = parameters.joinToString(" + ") {
      "CASE WHEN ${inName("' ' || $it")} AND instr(searchText, ' ' || $it) > 0 THEN 0 " +
        "WHEN ${inName(it)} THEN 1 ELSE 2 END"
    }
    return SimpleSQLiteQuery(
      "SELECT * FROM $table WHERE libraryId = ?1 AND $matches$named " +
        "ORDER BY CASE WHEN instr(searchText, ' ' || ?2 || char(10)) = 1 THEN 0 " +
        "WHEN instr(searchText, ' ' || ?2) = 1 THEN 1 ELSE 2 END, " +
        "$distance, $sortColumn, id LIMIT ?3",
      arrayOf<Any>(libraryId, SearchText.words(query).joinToString(" "), limit, *terms.toTypedArray()),
    )
  }

  /** Whether [needle] is first found before the end of the row's own name. */
  private fun inName(needle: String) = "instr(searchText, $needle) < instr(searchText, char(10))"

  private const val FIRST_TERM = 4
}
