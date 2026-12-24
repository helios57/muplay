package io.github.helios57.nitrosonic.database

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** What makes a query and a stored title comparable. The SQL half is `BrowseRepositoryTest`'s. */
class SearchTextTest {

  @Test
  fun `case is folded outside ASCII too`() {
    // The half SQLite cannot do: its own LIKE folds A-Z and nothing else.
    assertThat(SearchText.fold("ÜBER DEN Wolken")).isEqualTo(SearchText.fold("über den wolken"))
  }

  @Test
  fun `accents are dropped, whether they arrive as one character or two`() {
    assertThat(SearchText.fold("Björk")).isEqualTo("bjork")
    assertThat(SearchText.fold("Bjo\u0308rk")).isEqualTo("bjork")
    assertThat(SearchText.fold("Sigur Rós – Ágætis byrjun")).isEqualTo("sigur ros - agaetis byrjun")
  }

  @Test
  fun `letters no accent rule reaches are spelled out`() {
    assertThat(SearchText.fold("Röyksopp Straße Møller Łódź")).isEqualTo("royksopp strasse moller lodz")
  }

  @Test
  fun `an apostrophe is not something anybody has to type`() {
    val spellings = listOf("Don't Stop", "Don’t Stop", "Don´t Stop", "dont stop")
    assertThat(spellings.map(SearchText::fold)).containsOnly("dont stop")
  }

  @Test
  fun `other punctuation stays, because it is what tells two titles apart`() {
    assertThat(SearchText.fold("AC/DC 50% A_B")).isEqualTo("ac/dc 50% a_b")
  }

  @Test
  fun `a query is its words, however it was spaced`() {
    assertThat(SearchText.terms("  Kind\u00A0of   BLUE ")).containsExactly("kind", "of", "blue")
  }

  @Test
  fun `a query with nothing to look for has no words`() {
    assertThat(SearchText.terms("")).isEmpty()
    assertThat(SearchText.terms("   ")).isEmpty()
    // Folds away entirely; as a word it would be a substring of every row.
    assertThat(SearchText.terms("'")).isEmpty()
  }

  @Test
  fun `a dash between artist and title is not a word the row has to contain`() {
    assertThat(SearchText.terms("Björk – Jóga")).containsExactly("bjork", "joga")
    // ...unless it is all there is: "!!!" is a band.
    assertThat(SearchText.terms("!!!")).containsExactly("!!!")
  }

  @Test
  fun `a pasted paragraph is not a comparison per word per row`() {
    assertThat(SearchText.terms((1..200).joinToString(" "))).hasSize(SearchText.MAX_TERMS)
  }

  @Test
  fun `a name matches when every word of the query is in it, in any order`() {
    assertThat(SearchText.matches("Für den Morgen", "morgen fur")).isTrue()
    assertThat(SearchText.matches("Für den Morgen", "morgen abend")).isFalse()
    // Nothing to look for is not "everything matches".
    assertThat(SearchText.matches("Für den Morgen", " ")).isFalse()
  }

  @Test
  fun `a row stores its own name first and every field on its own line`() {
    assertThat(SearchText.of("Jóga", "Björk", "Homogenic")).isEqualTo(" joga\n bjork\n homogenic\n")
    // A missing artist leaves its line, so the first line is the name whatever else is absent.
    assertThat(SearchText.of("Jóga\n(live)", null, "Homogenic")).isEqualTo(" joga (live)\n \n homogenic\n")
  }
}
