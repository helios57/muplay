package io.github.helios57.nitrosonic.book

import io.github.helios57.nitrosonic.media.BookChapter
import io.github.helios57.nitrosonic.model.Bookmark
import io.github.helios57.nitrosonic.model.ShelfSort
import io.github.helios57.nitrosonic.model.SleepTimerState
import java.util.Locale
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

/**
 * The strings the book screens build rather than merely render.
 *
 * Asserted as exact strings, because they are what a journey looks a control up by.
 */
class BookLabelsTest {

  private val default = Locale.getDefault()

  @AfterEach
  fun restoreLocale() = Locale.setDefault(default)

  @Test
  fun `the speed reads as one decimal place with an x`() {
    // Three speeds, so a formatter that printed the raw float ("1.4000001x", which is what a
    // repeated `+ 0.1f` produces) fails, and one that hardcoded 1.0 fails twice.
    assertThat(formatSpeed(1.0f)).isEqualTo("Speed 1.0x")
    assertThat(formatSpeed(1.4f)).isEqualTo("Speed 1.4x")
    assertThat(formatSpeed(0.8f)).isEqualTo("Speed 0.8x")
  }

  @Test
  fun `a speed arrived at by stepping still reads as one decimal place`() {
    // `1.0f + 0.1f + 0.1f + 0.1f` is 1.3000001 in binary floating point, and the screen's faster
    // button produces exactly that. Rounding is what makes the control readable at all.
    var speed = 1.0f
    repeat(3) { speed += 0.1f }

    assertThat(formatSpeed(speed)).isEqualTo("Speed 1.3x")
  }

  @Test
  fun `the player's speed button says the number and nothing else`() {
    assertThat(speedText(1.4f)).isEqualTo("1.4x")
  }

  @Test
  fun `the speed's decimal separator is a dot under any default locale`() {
    // `"%.1f".format(1.4f)` renders "1,4" under a French default. This string is compared by an
    // `onNodeWithText` in a journey and is never parsed or persisted, so a locale-sensitive
    // separator is a suite that is green in CI and red on somebody's laptop.
    Locale.setDefault(Locale.FRANCE)

    assertThat(formatSpeed(1.4f)).isEqualTo("Speed 1.4x")
  }

  @Test
  fun `a chapter row is numbered from one`() {
    // Two chapters, so an implementation that dropped the `+ 1` -- or added it twice -- cannot
    // pass by coincidence on a single-chapter fixture.
    assertThat(chapterRowLabel(BookChapter(0, "Prologue", "m4b", 0, 0, 4_000, 0)))
      .isEqualTo("1. Prologue")
    assertThat(chapterRowLabel(BookChapter(2, "A Turn", "m4b", 0, 9_000, 15_000, 9_000)))
      .isEqualTo("3. A Turn")
  }

  @Test
  fun `a percentage is whole, and a book just opened has begun`() {
    assertThat(percentLabel(0.45)).isEqualTo("45%")
    assertThat(percentLabel(0.999)).isEqualTo("99%")
    assertThat(percentLabel(0.001)).isEqualTo("1%")
  }

  @Test
  fun `every filter and every order has its own words`() {
    assertThat(ShelfFilter.entries.map { it.label })
      .containsExactly("All", "In progress", "Not started", "Finished")
    assertThat(ShelfSort.entries.map { it.label }).containsExactly("Recent", "Title", "Author")
  }

  @Test
  fun `the sort button says what its one word is about`() {
    assertThat(sortLabel(ShelfSort.TITLE)).isEqualTo("Sorted by title")
    assertThat(sortLabel(ShelfSort.RECENT)).isEqualTo("Sorted by recent")
  }

  @Test
  fun `the skip buttons and their settings name the length they have`() {
    assertThat(skipBackLabel(10)).isEqualTo("Back 10 seconds")
    assertThat(skipForwardLabel(45)).isEqualTo("Forward 45 seconds")
    assertThat(skipChoiceLabel(45)).isEqualTo("45 s")
    assertThat(skipChoiceDescription(SKIP_BACK_HEADING, 45)).isEqualTo("Skip back 45 seconds")
    assertThat(skipChoiceDescription(SKIP_FORWARD_HEADING, 45)).isEqualTo("Skip forward 45 seconds")
  }

  @Test
  fun `a bookmark's delete button names its bookmark`() {
    val row = BookmarkRow(
      Bookmark(1, "book", "p1", 5_000, "The letter", 0), "The letter", "0:05", isInBook = true,
    )

    assertThat(deleteBookmarkLabel(row)).isEqualTo("Delete bookmark: The letter, 0:05")
    assertThat(bookmarksButtonLabel(3)).isEqualTo("Bookmarks (3)")
  }

  @Test
  fun `a book on a speaker says which one, and what does not work there`() {
    assertThat(playingOnLabel("Kitchen"))
      .isEqualTo("Playing on Kitchen at normal speed. Speed and skip silence work on this phone only.")
  }

  @Test
  fun `the sleep timer's button is the countdown while it runs, and always says what it is`() {
    val running = SleepTimerState.Running(872_000L, untilEndOfChapter = false, isFading = false)

    assertThat(sleepTimerText(SleepTimerState.Off)).isEqualTo("Sleep")
    assertThat(sleepTimerDescription(SleepTimerState.Off)).isEqualTo("Sleep timer")
    assertThat(sleepTimerText(running)).isEqualTo("14:32")
    assertThat(sleepTimerDescription(running)).isEqualTo("Sleep timer, 14:32 left")
  }

  @Test
  fun `the chapter counter and what is left of the chapter`() {
    assertThat(chapterCounterLabel(3, 12)).isEqualTo("Chapter 3 of 12")
    assertThat(chapterRemainingLabel(90_999L)).isEqualTo("1:30 left in chapter")
  }
}
