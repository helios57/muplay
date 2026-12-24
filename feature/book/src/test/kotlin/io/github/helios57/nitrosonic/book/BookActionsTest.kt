package io.github.helios57.nitrosonic.book

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** What the book screen offers, by where the listener is in the book. */
class BookActionsTest {

  @Test
  fun `a book nobody has opened is played, and can only be put away as finished`() {
    val actions = bookActions(hasStarted = false, isFinished = false, keepsPlace = false)

    assertThat(actions.primary).isEqualTo(BookPrimary.Play)
    assertThat(actions.menu).containsExactly(BookMenuItem.MarkFinished)
    assertThat(actions.losesPlace).isFalse
  }

  @Test
  fun `a book in progress resumes, and whatever forgets the place asks first`() {
    val actions = bookActions(hasStarted = true, isFinished = false, keepsPlace = false)

    assertThat(actions.primary).isEqualTo(BookPrimary.Resume)
    assertThat(actions.menu).containsExactly(
      BookMenuItem.StartOver, BookMenuItem.MarkFinished, BookMenuItem.MarkNotStarted,
    )
    assertThat(actions.losesPlace).isTrue
  }

  @Test
  fun `a book heard to its end has no place to go back to, so nothing offers one and nothing asks`() {
    val actions = bookActions(hasStarted = true, isFinished = true, keepsPlace = false)

    assertThat(actions.primary).isEqualTo(BookPrimary.ListenAgain)
    assertThat(actions.menu).containsExactly(BookMenuItem.MarkNotStarted)
    assertThat(actions.losesPlace).isFalse
  }

  @Test
  fun `a book marked finished half way can go back to its place, and listening again asks first`() {
    val actions = bookActions(hasStarted = true, isFinished = true, keepsPlace = true)

    assertThat(actions.primary).isEqualTo(BookPrimary.ListenAgain)
    assertThat(actions.menu)
      .containsExactly(BookMenuItem.NotFinishedYet, BookMenuItem.MarkNotStarted)
    assertThat(actions.losesPlace).isTrue
  }

  @Test
  fun `every action has its own words, and every menu entry says what it does to the place`() {
    assertThat(BookPrimary.entries.map { it.label }).doesNotHaveDuplicates()
    assertThat(BookPrimary.Resume.label).isEqualTo(RESUME_LABEL)
    assertThat(BookMenuItem.entries.map { it.label }).doesNotHaveDuplicates()
    assertThat(BookMenuItem.entries.map { it.effect }).doesNotHaveDuplicates()
    assertThat(BookMenuItem.MarkFinished.effect).contains("place is kept")
    assertThat(BookMenuItem.NotFinishedYet.effect).contains("where you stopped")
  }

  @Test
  fun `a finished book says it is finished rather than how little is left`() {
    assertThat(remainingLabel(remainingMs = 0L, isFinished = true)).isEqualTo(FINISHED_LABEL)
    assertThat(remainingLabel(remainingMs = 3_600_000L, isFinished = false)).isEqualTo("1 h 0 m left")
  }
}
