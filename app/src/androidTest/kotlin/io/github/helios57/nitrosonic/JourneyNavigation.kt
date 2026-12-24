package io.github.helios57.nitrosonic

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionCollection
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import io.github.helios57.nitrosonic.database.MediaProgressEntryPoint
import io.github.helios57.nitrosonic.database.SyncWatermarkEntryPoint
import io.github.helios57.nitrosonic.database.dao.MediaProgressDao
import io.github.helios57.nitrosonic.database.dao.SyncWatermarkDao
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking

/**
 * The walk from whatever state the app opened in to a **settled** library screen, shared by every
 * Tier 2 journey that starts there.
 *
 * One copy, deliberately. This sequence used to be duplicated verbatim in `BrowseJourneyTest` and
 * `ScopedShuffleJourneyTest`, and Plan 3 Task 10 would have made it three: a wording change on the
 * setup screen would then have reddened two suites and quietly fixed the third, which is how a
 * navigation helper becomes the thing that disagrees with itself.
 *
 * **What is shared here is navigation, not assertion.** The labels below are the ones this helper
 * has to *type into and tap* to get anywhere; every string a journey makes a claim about stays
 * duplicated inside that journey's own companion, because those are the black-box contract with
 * what a user sees and a shared constant would let a wording change pass unnoticed. See
 * `BrowseJourneyTest`'s own note.
 *
 * Three things this does that a naive version does not, all three required against the real app
 * rather than against a description of it:
 *
 *  1. **It waits for the start destination to be decided before reading it.**
 *     `StartDestinationViewModel` opens on `StartDestination.Loading`, which renders nothing at
 *     all, so a bare `onAllNodesWithText(SERVER_URL_LABEL).isNotEmpty()` taken immediately after
 *     launch answers "no setup needed" for the Loading frame and every caller then dies on a
 *     30-second timeout waiting for a screen it never navigated to.
 *  2. **It waits for the launch sync to settle.** `LibraryViewModel.init` calls `refresh()`, and
 *     on a first run that is what populates the mirror. Returning as soon as the Shuffle button
 *     exists hands the caller a screen whose album list is still empty.
 *  3. **It puts the browse selection back on the music library.** Which library is being browsed
 *     is process state, not screen state, so without this a journey opens on whichever library the
 *     journey before it last tapped. See the comment at that step for the measurement.
 *
 * What a library is for is answered by the two buttons under its name, which are called
 * `"<library>: Music"` and `"<library>: Audiobooks"`. The word on such a button is not a text of its
 * own, so `onAllNodesWithText("Music")` matches one node on that screen: the library's *name*.
 */
internal fun ComposeTestRule.reachLibraryScreen() {
  // Named, not bare. A missing `adb reverse tcp:4533 tcp:4533` is a *silent* connect timeout --
  // spike S1's finding -- so this is the wait that expires when the container is unreachable, and
  // an unnamed `ComposeTimeoutException` here is the least useful message this suite can produce.
  waitUntil("the app to decide between setup and the library", JOURNEY_TIMEOUT_MILLIS) {
    asksWhatLibrariesAreFor() ||
      listOf(SERVER_URL_LABEL, SHUFFLE_LABEL)
        .any { onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
  }
  if (onAllNodesWithText(SERVER_URL_LABEL).fetchSemanticsNodes().isNotEmpty()) {
    onNodeWithText(SERVER_URL_LABEL).performTextInput(SERVER_URL)
    onNodeWithText(USERNAME_LABEL).performTextInput(USERNAME)
    onNodeWithText(PASSWORD_LABEL).performTextInput(PASSWORD)
    onNodeWithText(CONNECT_LABEL).performClick()

    waitUntil("the server to answer the connect attempt", JOURNEY_TIMEOUT_MILLIS) {
      onAllNodesWithText(CONTINUE_LABEL).fetchSemanticsNodes().isNotEmpty()
    }
  }
  // On its own as well as after connecting: `NitroPlaybackServiceTest` signs in without tagging
  // anything, and an app left like that opens on this question.
  if (asksWhatLibrariesAreFor()) {
    onNodeWithContentDescription(MUSIC_IS_MUSIC).performClick()
    onNodeWithContentDescription(AUDIOBOOKS_IS_AUDIOBOOKS).performClick()
    onNodeWithText(CONTINUE_LABEL).performClick()
  }

  waitUntil("the library screen to be reached", JOURNEY_TIMEOUT_MILLIS) {
    onAllNodesWithText(SHUFFLE_LABEL).fetchSemanticsNodes().isNotEmpty()
  }
  // The launch sync has committed at least once, so the mirror really holds the seeded content.
  // See this helper's own doc, point 2, and `BrowseJourneyTest.theLibraryCanBeRefreshedFromTheScreen`
  // for why the watermark rather than the on-screen "Checking the server for changes…" message.
  waitUntil("the launch sync to commit a watermark", JOURNEY_TIMEOUT_MILLIS) {
    runBlocking { journeyWatermarkDao().read() } != null
  }

  // Point 3, and it is the reason this helper is not simply "wait for the Shuffle button": the
  // library being browsed is **process state**, so which library a journey opens on depends on
  // which journey ran before it.
  //
  // `LibrarySelection` is a `@Singleton` -- one instance for the whole process, shared so that
  // picking a library on the albums tab is still the library the folders tab shows. Instrumented
  // tests all run in one process and the choice outlives the activity, so a journey that taps the
  // Audiobooks chip leaves every journey after it browsing audiobooks: the rest of its own class,
  // and every class the runner happens to schedule later.
  //
  // Measured on `muplay37`, both directions on the identical tree:
  //
  //     BrowseJourneyTest#theLibraryScreenListsTheAlbumsOfTheSelectedLibrary
  //       -> green, alone
  //     ...#switchingLibraryShowsTheOtherLibrarysContentAndOnlyThat then that same test
  //       -> red: 30 s waiting for "Test Album", which the audiobook library does not contain
  //
  // Three journeys switch (`ScopedShuffleJourneyTest` twice, `BrowseJourneyTest`,
  // `AlbumRouteJourneyTest`) and none of them can put it back on the others' behalf, because the
  // leak crosses class boundaries. This funnel is the only place that sees all twelve callers.
  //
  // Tapped, not reset through an entry point: a chip is what a user has, and a journey that
  // arranges its starting state by reaching into a singleton is a journey that can pass on a
  // screen nobody could operate. The tap is unconditional -- re-selecting the library already
  // selected is what a user re-tapping a chip gets, and it costs one recomposition.
  onAllNodesWithText(MUSIC_LIBRARY).notTheMiniPlayer()[LIBRARY_CHIP].performClick()

  // **Not the chip's own `selected` state, which flips one emission too early.** `LibraryViewModel`
  // combines the selection with an `albums` flow that `flatMapLatest`es into a Room query, so the
  // first `Content` after a switch carries the new selection beside the *previous* library's album
  // list. A caller that reads "there are Open buttons" in that window clicks a book. The seeded
  // music album is in the emission after it, and only in that one.
  waitUntil("the music library's own albums to be the list on screen", JOURNEY_TIMEOUT_MILLIS) {
    onAllNodesWithText(MUSIC_ALBUM).notTheMiniPlayer().fetchSemanticsNodes().isNotEmpty()
  }
}

private fun ComposeTestRule.asksWhatLibrariesAreFor(): Boolean =
  onAllNodesWithContentDescription(MUSIC_IS_MUSIC).fetchSemanticsNodes().isNotEmpty()

/** The real singleton [SyncWatermarkDao] the app itself syncs through. */
internal fun journeyWatermarkDao(): SyncWatermarkDao =
  EntryPointAccessors.fromApplication(
    InstrumentationRegistry.getInstrumentation().targetContext.applicationContext,
    SyncWatermarkEntryPoint::class.java,
  ).syncWatermarkDao()

/** ci/navidrome.compose.yml's credentials, reached over `adb reverse tcp:4533 tcp:4533`. */
internal const val SERVER_URL = "http://localhost:4533"
internal const val USERNAME = "admin"
internal const val PASSWORD = "testpass"

// The labels this helper types into and taps. Only these -- see the doc above on why every
// *asserted* label stays inside the journey that asserts it.
private const val SERVER_URL_LABEL = "Server URL"
private const val USERNAME_LABEL = "Username"
private const val PASSWORD_LABEL = "Password"
private const val CONNECT_LABEL = "Connect"
private const val CONTINUE_LABEL = "Continue"
private const val MUSIC_IS_MUSIC = "Music: Music"
private const val AUDIOBOOKS_IS_AUDIOBOOKS = "Audiobooks: Audiobooks"

/**
 * The library screen's own Shuffle button, which is how this helper knows it has arrived. Also
 * asserted by name in `ScopedShuffleJourneyTest` and `PlaybackJourneyTest`, which keep their own
 * copies for that.
 */
private const val SHUFFLE_LABEL = "Shuffle this library"

/**
 * The music library's chip on the library screen, and the one album `ci/seed-fixtures.sh` puts in
 * it -- what this helper taps and then waits for, to undo the selection an earlier journey left
 * behind. Duplicated from `BrowseJourneyTest` and `AlbumRouteJourneyTest` rather than shared with
 * them, the same rule [SHUFFLE_LABEL] follows: these journeys are a black-box walk through what a
 * user sees, and one shared constant would let a change to that pass unnoticed in all three.
 *
 * `ci/configure-libraries.sh` renames Navidrome's pinned library 1 to "Music"; the chip carries the
 * library's own name, so this is the server's string rather than the app's.
 */
private const val MUSIC_LIBRARY = "Music"
private const val MUSIC_ALBUM = "Test Album"

/** The chip, not the label inside it -- `AlbumRouteJourneyTest`'s own note on why an index. */
private const val LIBRARY_CHIP = 0

/** Generous: a first sync fetches every album and every album's tracks over the loopback. */
private const val JOURNEY_TIMEOUT_MILLIS = 30_000L

// ---- Audiobooks ---------------------------------------------------------------------------------

/**
 * From the library screen to the audiobook shelf.
 *
 * Plan 4 Task 10. Until these helpers existed nothing in `:app` had ever navigated to
 * [io.github.helios57.nitrosonic.ui.navigation.BookshelfRoute] or [io.github.helios57.nitrosonic.ui.navigation.BookRoute] — both keys
 * measured **0 lines covered**, and `NitrosonicApp`'s own comment beside those two `entry` blocks says
 * so from the other side.
 *
 * The same stance as everything above: what is shared here is *navigation*, and the strings it taps
 * are duplicated from `:feature:book`'s `BookLabels.kt` rather than imported from it, so a wording
 * change is caught rather than silently followed.
 */
internal fun ComposeTestRule.openBookshelf() {
  onNodeWithText(BOOKS_LABEL).performClick()
  waitUntil("the bookshelf to leave its loading state", JOURNEY_TIMEOUT_MILLIS) {
    onAllNodesWithText(LOADING_BOOKS_LABEL).fetchSemanticsNodes().isEmpty()
  }
}

/**
 * Taps a book on the shelf and waits for its own screen.
 *
 * **Not `onNodeWithText(title)`**, and the reason is the mini player: it renders the playing item's
 * title too, so from the second visit onwards there are *two* nodes carrying a book's name and the
 * single-node matcher throws before anything is asserted. The mini player's whole `Row` carries
 * `contentDescription = "Now playing"` (`MiniPlayer` sets it so a journey has a handle on the bar),
 * which is what tells the two apart — a filter on the *bar*, not on a position on screen, so it
 * needs no re-measuring at another screen density.
 */
internal fun ComposeTestRule.openBookNamed(title: String) {
  waitUntil("the bookshelf to list \"$title\"", JOURNEY_TIMEOUT_MILLIS) {
    bookRows(title).fetchSemanticsNodes().isNotEmpty()
  }
  bookRows(title)[0].performClick()
  waitUntil("\"$title\"'s own screen", JOURNEY_TIMEOUT_MILLIS) {
    onAllNodesWithText(CHAPTERS_HEADING).fetchSemanticsNodes().isNotEmpty()
  }
}

/**
 * Plays the open book from its first second, whatever state an earlier test left it in.
 *
 * The book screen's one button depends on the state: `Play` on a book never opened, which has no
 * position to resume, and `Listen again` on a finished one. Next to `Resume` the way to the start is
 * in the menu. What gives up a position asks first.
 */
internal fun ComposeTestRule.startBookFromTheTop() {
  waitForIdle()
  when {
    onAllNodesWithText(RESUME_LABEL).fetchSemanticsNodes().isNotEmpty() -> {
      onNodeWithContentDescription(BOOK_MENU_LABEL).performClick()
      onNodeWithText(START_OVER_LABEL).performClick()
      waitUntil("the start-over confirmation", JOURNEY_TIMEOUT_MILLIS) {
        onAllNodesWithText(START_OVER_CONFIRM).fetchSemanticsNodes().isNotEmpty()
      }
      onNodeWithText(START_OVER_CONFIRM).performClick()
    }
    onAllNodesWithText(LISTEN_AGAIN_LABEL).fetchSemanticsNodes().isNotEmpty() -> {
      onNodeWithText(LISTEN_AGAIN_LABEL).performClick()
      waitForIdle()
      // Asked only of a book that was marked finished with a place still in it.
      if (onAllNodesWithText(START_OVER_CONFIRM).fetchSemanticsNodes().isNotEmpty()) {
        onNodeWithText(START_OVER_CONFIRM).performClick()
      }
    }
    else -> onAllNodesWithText(PLAY_BOOK_LABEL).notTheMiniPlayer()[0].performClick()
  }
}

private const val RESUME_LABEL = "Resume"
private const val BOOK_MENU_LABEL = "More for this book"
private const val START_OVER_LABEL = "Start from the beginning"
private const val START_OVER_CONFIRM = "Start again"
private const val LISTEN_AGAIN_LABEL = "Listen again"
private const val PLAY_BOOK_LABEL = "Play"

private fun ComposeTestRule.bookRows(title: String): SemanticsNodeInteractionCollection =
  onAllNodesWithText(title).notTheMiniPlayer()

// ---- telling the app's content apart from the bar above it -------------------------------------

/**
 * Drops the mini player bar from a text match.
 *
 * **A text matcher that does not do this is reading the app's own "now playing" bar as library
 * content.** `MiniPlayer` puts a `contentDescription` on a `MergeDescendants` row, so the playing
 * track's title *and artist* both resolve to the bar node itself on the merged tree — measured:
 *
 *     ContentDescription = '[Now playing]'
 *     Text = '[Test Book, Test Author]'
 *     MergeDescendants = 'true'
 *
 * That is not a hypothetical collision with a badly-chosen fixture. `books.tsv` gives the seeded
 * book's one file the track title `Test Book` and the artist `Test Author`, and the music tracks
 * the artist `Test Artist` — so the strings the bar can carry are exactly the strings these
 * journeys assert on, and the app has to be playing something for it to matter, which by the
 * second class in a full run it always is.
 *
 * Three ways it goes wrong, all three measured on this suite rather than reasoned about:
 *
 *  - `onNodeWithText(title)` throws *"Expected exactly '1' node but found '2'"* — the failure that
 *    sent `TranscodeSeekJourneyTest` red in two consecutive full runs while passing alone.
 *  - `assertDoesNotExist()` finds the bar and reports a **library-scoping leak that did not
 *    happen** — the app's central promise, wrongly failed.
 *  - a `check(... .isNotEmpty())` written to prove some list is non-empty is satisfied by the bar
 *    **on that list's behalf**, so it keeps passing over an empty one. A false green on the guard
 *    whose whole job is to stop the assertion beside it being vacuous.
 *
 * `ScopedShuffleJourneyTest.aMusicShuffleIsScopedEvenWhileTheMiniPlayerIsShowingABook` drives the
 * first two deterministically, so this filter has a test that goes red when it is removed rather
 * than a comment claiming it matters.
 *
 * Shared here rather than copied: the same idea had been written three times independently — a
 * private `notTheMiniPlayer` in `PlaybackJourneyTest`, the inline matcher its `shuffledRows` still
 * uses (which stays, being a compound "clickable text row that is not the bar"), and `bookRows`
 * above — and not at all in the five journeys that needed it.
 */
internal fun SemanticsNodeInteractionCollection.notTheMiniPlayer(): SemanticsNodeInteractionCollection =
  filter(hasContentDescription(MINI_PLAYER_LABEL).not())

/**
 * The one node carrying [text] that is **not** the mini player bar.
 *
 * The drop-in for `onNodeWithText(text)` in a journey, and it keeps that matcher's strictness:
 * still exactly one node, so two genuine copies of a row are still a loud failure. See
 * [notTheMiniPlayer] for what it is dropping and why.
 */
internal fun ComposeTestRule.onNodeWithTextOutsideMiniPlayer(text: String): SemanticsNodeInteraction =
  onNode(hasText(text) and hasContentDescription(MINI_PLAYER_LABEL).not())

/**
 * The one pause control on screen, whichever surface is showing it.
 *
 * All three of them label it with the same word -- as an icon's `contentDescription` since the
 * design pass, which is the same accessible name and the same string — `:feature:player`'s full player, `:feature:book`'s
 * book player, and the mini player under everything else — and exactly one of them is ever visible
 * at a time, because `NitrosonicApp` hides the mini player on both player screens. The count is
 * therefore asserted rather than assumed: a helper that quietly clicked nothing would make every
 * assertion after it meaningless, which is the failure this repository keeps finding in its own
 * gates.
 */
internal fun ComposeTestRule.pausePlayback() {
  waitUntil("a pause control to be on screen", JOURNEY_TIMEOUT_MILLIS) {
    onAllNodesWithContentDescription(PAUSE_LABEL).fetchSemanticsNodes().isNotEmpty()
  }
  val found = onAllNodesWithContentDescription(PAUSE_LABEL).fetchSemanticsNodes().size
  check(found == 1) { "expected exactly one \"$PAUSE_LABEL\" control on screen, found $found" }
  onNodeWithContentDescription(PAUSE_LABEL).performClick()
}

/**
 * Backs out to the library screen with real system back presses.
 *
 * A real `pressBack` and not the arrow in a screen's header: not every screen on the way has one,
 * and the player's is called something else.
 *
 * The Shuffle check happens **before** each press, never after: a back press on the library screen
 * finishes the activity, and every Espresso call after that dies with `NoActivityResumedException`
 * naming nothing that happened here.
 */
internal fun ComposeTestRule.pressBackToLibraryScreen() {
  repeat(MAX_BACK_PRESSES) {
    if (onAllNodesWithText(SHUFFLE_LABEL).fetchSemanticsNodes().isNotEmpty()) return
    Espresso.pressBack()
    waitForIdle()
  }
  throw AssertionError(
    "the library screen was still not on top after $MAX_BACK_PRESSES back presses",
  )
}

/** The real singleton [MediaProgressDao] — the table the app itself writes listening positions to. */
internal fun journeyProgressDao(): MediaProgressDao =
  EntryPointAccessors.fromApplication(
    InstrumentationRegistry.getInstrumentation().targetContext.applicationContext,
    MediaProgressEntryPoint::class.java,
  ).mediaProgressDao()

/**
 * The navigation bar's shelf tab. `TopLevelDestination.Books`'s label.
 *
 * This used to be a card in the middle of the library screen's album list. It is now one of four
 * tabs, so it is present on every browse screen rather than only on the library screen -- which is
 * what lets this helper reach the shelf from wherever a journey happens to be.
 */
private const val BOOKS_LABEL = "Books"

/** `BookshelfScreen`'s loading state. The shelf renders this and nothing else until it has rows. */
private const val LOADING_BOOKS_LABEL = "Loading books"

/** `BookScreen`'s chapter heading — present on every book, chapters extracted or not. */
private const val CHAPTERS_HEADING = "Chapters"

/** Shared by `PlayerScreen`, `BookPlayerScreen` and `MiniPlayer`. */
private const val PAUSE_LABEL = "Pause"

/** `MiniPlayer`'s own accessible name — what tells the bar apart from the content under it. */
private const val MINI_PLAYER_LABEL = "Now playing"

/** Book player -> book -> shelf -> library is three; the fourth is the margin that reports rather than exits. */
private const val MAX_BACK_PRESSES = 4
