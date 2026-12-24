package io.github.helios57.nitrosonic.book

import io.github.helios57.nitrosonic.media.BookChapter
import io.github.helios57.nitrosonic.model.ShelfSort
import io.github.helios57.nitrosonic.model.SleepTimerState
import java.util.Locale

/**
 * **Its own file, on purpose**, and the reason is this module's most load-bearing convention:
 * every top-level declaration in one Kotlin file compiles into that file's single file-class, and
 * a coverage floor can only filter by class name. The `@Composable` screens beside this file
 * measure LINE 0 from the fast tier, so anything sharing a file with one is ungateable -- which is
 * exactly what `CoverArtCacheKey.kt`'s own header records about `coverArtCacheKey` before it was
 * split out of `CoverArt.kt`. The two functions below are gated today because they are here.
 *
 * The constants are `internal const val`, so they are inlined at every use site and carry no
 * counters of their own. They are in one file rather than at the bottom of three screens because
 * they are this feature's **contract with the journeys** (Plan 4 Task 10): a journey finds a
 * control by typing the string out again, deliberately, so that a wording change is caught rather
 * than silently followed -- and one file is where somebody changing a word will see all of them.
 */

// ---- The shelf ----

/** The heading over everything that is not part-way through. */
internal const val BOOKSHELF_TITLE = "Books"
internal const val CONTINUE_LISTENING_LABEL = "Continue listening"
internal const val LOADING_BOOKS_LABEL = "Loading books"
/**
 * Deliberately not the plan's "No audiobooks in this library", which is wrong twice: the shelf is
 * every audiobook library at once, not one, and the sentence tells a listener nothing they can act
 * on. The `Books` button is unconditional -- it shows for somebody who has never tagged a library,
 * which is exactly the person who has never heard that a library has a role -- so this string is
 * that person's only explanation, and it names the screen that fixes it.
 */
internal const val NO_BOOKS_LABEL = "No audiobooks yet. Mark a library as audiobooks in setup."
internal const val RESUME_LABEL = "Resume"

/** Books there are, and the filter lets none of them through. */
internal const val NOTHING_IN_FILTER_LABEL = "No books here. Choose another filter to see the rest."

/** What each filter chip says. */
internal val ShelfFilter.label: String
  get() = when (this) {
    ShelfFilter.ALL -> "All"
    ShelfFilter.IN_PROGRESS -> "In progress"
    ShelfFilter.NOT_STARTED -> "Not started"
    ShelfFilter.FINISHED -> "Finished"
  }

/** What each order is called in the menu, and on the button that opens it. */
internal val ShelfSort.label: String
  get() = when (this) {
    ShelfSort.RECENT -> "Recent"
    ShelfSort.TITLE -> "Title"
    ShelfSort.AUTHOR -> "Author"
  }

/** The accessible name of the sort button, whose text is the order alone. */
internal fun sortLabel(sort: ShelfSort): String = "Sorted by ${sort.label.lowercase(Locale.ROOT)}"

/** "45%". Whole percent, and 1% for a book just opened: "0%" says nothing was heard. */
internal fun percentLabel(fraction: Double): String = "${(fraction * 100).toInt().coerceAtLeast(1)}%"

// ---- One book ----

internal const val LOADING_BOOK_LABEL = "Loading this book…"
internal const val BOOK_NOT_FOUND_LABEL = "That book is no longer in your library."
internal const val START_OVER_LABEL = "Start from the beginning"
internal const val PLAY_BOOK_LABEL = "Play"
internal const val LISTEN_AGAIN_LABEL = "Listen again"
internal const val FINISHED_LABEL = "Finished"
internal const val MARK_FINISHED_LABEL = "Mark as finished"
internal const val NOT_FINISHED_YET_LABEL = "Not finished yet"
internal const val MARK_NOT_STARTED_LABEL = "Mark as not started"
internal const val NOT_STARTED_CONFIRM_TITLE = "Mark this book as not started?"
internal const val NOT_STARTED_CONFIRM = "Forget my place"
internal const val START_OVER_CONFIRM_TITLE = "Start this book again?"
internal const val START_OVER_CONFIRM_TEXT = "Your place in this book will be forgotten."
internal const val START_OVER_CONFIRM = "Start again"
internal const val CANCEL_LABEL = "Cancel"

/** The three dots in the book screen's header. */
internal const val BOOK_MENU_LABEL = "More for this book"
internal const val CHAPTERS_HEADING = "Chapters"

/**
 * Chapter extraction is an HTTP round trip per file, so this is a second or so of every book's
 * life. It is a distinct string from [LOADING_BOOK_LABEL] because the rest of the screen has
 * already rendered by then -- "loading" over a fully drawn book reads as a stuck screen.
 */
internal const val CHAPTERS_LOADING_LABEL = "Reading chapters…"

/**
 * The chapter read threw -- an unreachable server, a stalled range request into a `moov` atom.
 *
 * **It names what still works**, because that is the whole point of the state it renders: a
 * chapter-read failure leaves the cover, the position, both settings and `Resume` on screen and
 * usable, and a bare "something went wrong" would send a listener back to the shelf for no reason.
 * The word `Resume` is the button's own [RESUME_LABEL], which is what makes the sentence a pointer
 * at something rather than a consolation.
 */
internal const val CHAPTERS_UNAVAILABLE_LABEL =
  "Couldn't read the chapters. Resume still plays this book."

/**
 * The retry beside it.
 *
 * `Message` defaults its own retry label to this same word, and this constant is passed explicitly
 * anyway: `:feature:book`'s instrumented suite finds every control by typing its string out, so a
 * word it depends on belongs in this file with the others rather than in another module's default
 * argument, where a change would move this screen's wording silently.
 */
internal const val RETRY_CHAPTERS_LABEL = "Try again"
internal const val SKIP_SILENCE_LABEL = "Skip silence"
internal const val BOOK_SCRUBBER_LABEL = "Position in the book"

// ---- Bookmarks, on the book screen and in the player ----

internal const val BOOKMARKS_LABEL = "Bookmarks"
internal const val ADD_BOOKMARK_LABEL = "Add bookmark"

/** What the player's button for it says; [ADD_BOOKMARK_LABEL] is what it is called. */
internal const val ADD_BOOKMARK_TEXT = "Bookmark"
internal const val BOOKMARK_NOTE_LABEL = "Note (optional)"
internal const val SAVE_BOOKMARK_LABEL = "Save"
internal const val BOOKMARK_DELETED_LABEL = "Bookmark deleted"
internal const val UNDO_LABEL = "Undo"

/** The title of a bookmark with no note, in a file whose chapter is not known. */
internal const val UNTITLED_BOOKMARK_LABEL = "Bookmark"

/** In the place of the time, for a bookmark in a file the server no longer has. */
internal const val BOOKMARK_FILE_GONE_LABEL = "No longer in this book"

/** One name per row: "Delete" on each of five buttons tells a screen reader nothing. */
internal fun deleteBookmarkLabel(row: BookmarkRow): String =
  "Delete bookmark: ${row.title}, ${row.place}"

/** "Bookmarks (3)", on the player's button that opens the list. */
internal fun bookmarksButtonLabel(count: Int): String = "$BOOKMARKS_LABEL ($count)"

// ---- The player ----

internal const val CLOSE_PLAYER_LABEL = "Close player"
internal const val NOTHING_PLAYING_LABEL = "Nothing playing"
internal const val PLAY_LABEL = "Play"
internal const val PAUSE_LABEL = "Pause"

/**
 * What the play button is called once playback has failed, because pressing it then **re-prepares**
 * the player rather than playing -- see `BookPlayerViewModel.playPause`. A screen reader user told
 * "Play" who hears nothing has been misled by the label as well as by the silence.
 *
 * The same words as [RETRY_CHAPTERS_LABEL] and a separate constant on purpose: they are two
 * different contracts on two different screens (that one is the book screen's chapter list, this
 * one is the player's transport), and folding them into one would mean a wording change on either
 * screen silently changing the other.
 */
internal const val RETRY_PLAYBACK_LABEL = "Try again"
internal const val PREVIOUS_CHAPTER_LABEL = "Previous chapter"
internal const val NEXT_CHAPTER_LABEL = "Next chapter"
internal const val CHAPTER_SCRUBBER_LABEL = "Position in the chapter"
internal const val SKIP_LENGTHS_LABEL = "Skip buttons"

/** What the button that opens them says. */
internal const val SKIP_LENGTHS_TEXT = "Skip"

/** Puts away the player's small dialogs, whose choices have taken effect already. */
internal const val DONE_LABEL = "Done"
internal const val SHOW_CURRENT_CHAPTER_LABEL = "Show current chapter"
internal const val SPEED_LABEL = "Speed"

/** Where the speed controls were, while the book plays on [speaker]. */
internal fun playingOnLabel(speaker: String): String =
  "Playing on $speaker at normal speed. Speed and skip silence work on this phone only."

internal const val SLOWER_LABEL = "Slower"
internal const val FASTER_LABEL = "Faster"
internal const val SLEEP_TIMER_LABEL = "Sleep timer"
internal const val END_OF_CHAPTER_LABEL = "End of chapter"
internal const val CANCEL_TIMER_LABEL = "Turn off sleep timer"
internal const val CANCEL_TIMER_TEXT = "Turn off"

/** What the sleep timer's button says: while a timer runs, the button is the countdown. */
internal fun sleepTimerText(timer: SleepTimerState): String = when (timer) {
  SleepTimerState.Off -> "Sleep"
  is SleepTimerState.Running -> formatClock(timer.remainingMs)
}

/** What that button is called. "14:32" on its own could be anything. */
internal fun sleepTimerDescription(timer: SleepTimerState): String = when (timer) {
  SleepTimerState.Off -> SLEEP_TIMER_LABEL
  is SleepTimerState.Running -> "$SLEEP_TIMER_LABEL, ${formatClock(timer.remainingMs)} left"
}

/** What the running timer's extend button says, and what it is called. */
internal const val EXTEND_TIMER_LABEL = "+5 min"
internal const val EXTEND_TIMER_DESCRIPTION = "Add 5 minutes"

/** The player's cover art. The shelf's rows pass `null` -- see `BookCover`. */
internal const val BOOK_COVER_LABEL = "Book cover"

internal fun skipBackLabel(seconds: Int): String = "Back $seconds seconds"

internal fun skipForwardLabel(seconds: Int): String = "Forward $seconds seconds"

/** The two headings over the lengths a skip button can have. */
internal const val SKIP_BACK_HEADING = "Skip back"
internal const val SKIP_FORWARD_HEADING = "Skip forward"

/** One length to choose. */
internal fun skipChoiceLabel(seconds: Int): String = "$seconds s"

/** Its accessible name: the same five lengths are on screen twice, under two headings. */
internal fun skipChoiceDescription(heading: String, seconds: Int): String = "$heading $seconds seconds"

/** "Chapter 3 of 12". */
internal fun chapterCounterLabel(number: Int, count: Int): String = "Chapter $number of $count"

/** Under the chapter's slider. Rounded down like the clock beside it, and at the book's speed. */
internal fun chapterRemainingLabel(remainingMs: Long): String =
  "${formatClock(remainingMs)} left in chapter"

/**
 * "Speed 1.4x".
 *
 * [Locale.ROOT], and this is not defensive noise -- it is the same defect `formatClock` documents
 * one file over. `"%.1f".format(1.4f)` under a French or German default locale renders **"1,4"**,
 * and this string is compared by an `onNodeWithText("Speed 1.4x")` in a journey, never persisted
 * and never parsed. A locale-sensitive decimal separator here is a suite that is green on the CI
 * emulator and red on a developer's machine, for a reason nothing in the failure names.
 */
internal fun formatSpeed(speed: Float): String = "$SPEED_LABEL ${speedText(speed)}"

/** The number alone, on the player's speed button. With the word the tools need a second row. */
internal fun speedText(speed: Float): String = "${String.format(Locale.ROOT, "%.1f", speed)}x"

/**
 * "3. A Turn" -- one-based, because [BookChapter.index] is zero-based and "Chapter 0" is not a
 * thing anybody says. The same `+ 1` `bookPlayerUiState` applies to `chapterNumber`, and it is
 * here rather than inlined into two screens so the two cannot disagree about it.
 */
internal fun chapterRowLabel(chapter: BookChapter): String = "${chapter.index + 1}. ${chapter.title}"
