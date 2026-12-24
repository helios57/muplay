package io.github.helios57.nitrosonic.media.browse

import android.content.Context
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.helios57.nitrosonic.database.BrowseTreeRepository
import io.github.helios57.nitrosonic.media.NoOpPlayer
import io.github.helios57.nitrosonic.media.QueueRepository
import io.github.helios57.nitrosonic.model.browse.BrowseExtras
import io.github.helios57.nitrosonic.model.browse.BrowseId
import io.github.helios57.nitrosonic.model.browse.BrowseSurface
import io.github.helios57.nitrosonic.model.browse.BrowseSurfaces
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The browse tree, read by a **real `MediaBrowser`** from a **real `MediaLibrarySession`** carrying
 * the **real `NitrosonicLibraryCallback`**, over Media3's own controller/session plumbing.
 *
 * ### What this reaches, exactly, and what it does not
 *
 * Reached: `MediaBrowser.getLibraryRoot/getChildren/getItem` -> `MediaControllerImplBase` ->
 * `IMediaSession` -> `MediaLibrarySessionImpl` -> this project's callback -> `BrowseTreeRepository`
 * -> a **real Room database** -> back through `LibraryResult.toBundle()` and the `MediaItem`
 * bundling Media3 does on every library result. Every id, title, subtitle, media type, duration and
 * extras `Bundle` asserted below made that round trip; none of it is read off an object the test
 * handed to itself. The connection hints that select a surface are the same mechanism `:wear` uses
 * in production, which is what makes the car and watch branches exercisable with no car and no
 * watch -- Android Auto is projection, so this code path runs on a phone in production too.
 *
 * Not reached, and stated rather than implied:
 *
 *   * **The service.** `NitroPlaybackService` is `@AndroidEntryPoint` and needs a `@HiltAndroidApp`
 *     host, which a library module's self-instrumenting APK does not have; the cross-process
 *     journey through the exported service belongs in `:app`'s instrumented suite, which this lane
 *     does not own. What that adds over this file is process boundary and Hilt graph assembly --
 *     not a browse decision.
 *   * **`SyncEngine`.** The tree reads the mirror and never the server, so the mirror is seeded
 *     directly (see [BrowseGraph]). Filling the mirror from Navidrome is Plan 2's, and tested there.
 *
 * Method names are camelCase because `minSdk 26` compiles DEX 035, which forbids a space in any
 * `SimpleName` -- a backticked instrumented test does not dex at all.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class BrowseTreeBrowserTest {

  private lateinit var context: Context
  private lateinit var graph: BrowseGraph
  private lateinit var callback: NitrosonicLibraryCallback
  private lateinit var session: MediaLibrarySession
  private val browsers = mutableListOf<MediaBrowser>()

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    graph = BrowseGraph.create(context)
    callback = graph.callback(context)
    onMain {
      session = MediaLibrarySession.Builder(context, NoOpPlayer(), callback)
        // Unique per test: Media3 refuses a second session with an id already in use in the
        // process, and this suite builds one per test method.
        .setId("browse-tree-${System.nanoTime()}")
        .build()
    }
  }

  @After
  fun tearDown() {
    onMain {
      browsers.forEach(MediaBrowser::release)
      session.player.release()
      session.release()
    }
    browsers.clear()
    callback.release()
    graph.close()
  }

  // ---- the root ------------------------------------------------------------------------------

  @Test
  fun theRootIsBrowsableAndCarriesTheContentStyleTheSurfaceAskedFor() {
    val car = awaitItem(browser(BrowseSurfaces.HINT_CAR)) { it.getLibraryRoot(null) }
    val watch = awaitItem(browser(BrowseSurfaces.HINT_WATCH)) { it.getLibraryRoot(null) }

    assertThat(car.mediaId).isEqualTo("nitrosonic/root")
    assertThat(car.mediaMetadata.isBrowsable).isTrue
    assertThat(car.mediaMetadata.isPlayable).isFalse
    assertThat(car.mediaMetadata.title?.toString()).isEqualTo("Nitrosonic")
    // Two surfaces, one assertion: a root whose extras were a constant answers the same for both.
    assertThat(
      listOf(car, watch).map {
        requireNotNull(it.mediaMetadata.extras).getInt(BrowseExtras.CONTENT_STYLE_BROWSABLE)
      },
    ).containsExactly(BrowseExtras.STYLE_GRID, BrowseExtras.STYLE_LIST)
    assertThat(requireNotNull(car.mediaMetadata.extras).getBoolean(BrowseExtras.CONTENT_STYLE_SUPPORTED))
      .isTrue
  }

  @Test
  fun eachSurfaceReceivesItsOwnRootChildrenInOrder() {
    // The assertion this whole plan turns on. Three surfaces, three exact ordered lists, read over
    // real Media3 plumbing. `containsExactly`, never `contains` -- the order is what a driver reads.
    assertThat(childIds(BrowseSurfaces.HINT_CAR, "nitrosonic/root")).containsExactly(
      "nitrosonic/continue", "nitrosonic/books", "nitrosonic/albums", "nitrosonic/artists",
    )
    assertThat(childIds(BrowseSurfaces.HINT_WATCH, "nitrosonic/root")).containsExactly(
      "nitrosonic/continue", "nitrosonic/books", "nitrosonic/albums",
    )
    assertThat(childIds(hint = null, parentId = "nitrosonic/root")).containsExactly(
      "nitrosonic/continue", "nitrosonic/books", "nitrosonic/albums", "nitrosonic/artists", "nitrosonic/libraries",
    )
  }

  @Test
  fun theCarRootNeverExceedsTheFourTabsAHostWillRender() {
    // A fifth root child is dropped by Android Auto silently. The number is `BrowseSurface`'s own
    // constant rather than a literal 4 here, so the two cannot drift.
    assertThat(childIds(BrowseSurfaces.HINT_CAR, "nitrosonic/root").size)
      .isLessThanOrEqualTo(BrowseSurface.MAX_CAR_ROOT_TABS)
  }

  // ---- Continue: the one shelf whose length is a property of the surface -----------------------

  @Test
  fun theContinueShelfIsMostRecentFirstAndIsCutToTheSurfacesOwnLimit() {
    // Six started books, a car limit of eight and a watch limit of five: the car list is the whole
    // shelf and the watch list is its first five. Both exact and ordered, so a shelf sorted by
    // title, by id, or not at all fails, and so does a limit read from the wrong surface.
    assertThat(childIds(BrowseSurfaces.HINT_CAR, "nitrosonic/continue")).containsExactly(
      "nitrosonic/book/bk-second",
      "nitrosonic/book/bk-test",
      "nitrosonic/book/bk-alpha",
      "nitrosonic/book/bk-beta",
      "nitrosonic/book/bk-gamma",
      "nitrosonic/book/bk-multi",
    )
    assertThat(childIds(BrowseSurfaces.HINT_WATCH, "nitrosonic/continue")).containsExactly(
      "nitrosonic/book/bk-second",
      "nitrosonic/book/bk-test",
      "nitrosonic/book/bk-alpha",
      "nitrosonic/book/bk-beta",
      "nitrosonic/book/bk-gamma",
    )
    // The finished book is absent from both, which is the promise "Continue" makes.
    assertThat(childIds(hint = null, parentId = "nitrosonic/continue"))
      .doesNotContain("nitrosonic/book/bk-tail")
  }

  @Test
  fun aContinueRowSaysHowMuchOfThatParticularBookIsLeft() {
    // Six distinct remaining times from six distinct positions. A subtitle built from a constant --
    // or from the *file's* position instead of the book's -- fails on `bk-test`, whose stored row
    // is 20 s into part two of a three-part book and whose book position is therefore 120 s.
    assertThat(childTitles(BrowseSurfaces.HINT_CAR, "nitrosonic/continue", { subtitleOf() }))
      .containsExactly(
        "Cy Chapter · 2 min left",
        "Bea Bookwright · 8 min left",
        "Eve Reader · 1 min left",
        "Fay Speaker · 2 min left",
        "Gil Voice · 2 min left",
        "Dee Narrator · 3 min left",
      )
  }

  // ---- Books ---------------------------------------------------------------------------------

  @Test
  fun theBooksTabListsEveryBookAlphabeticallyWhichIsNotTheContinueOrder() {
    val books = childIds(BrowseSurfaces.HINT_CAR, "nitrosonic/books")

    assertThat(books).containsExactly(
      "nitrosonic/book/bk-alpha",
      "nitrosonic/book/bk-beta",
      "nitrosonic/book/bk-empty",
      "nitrosonic/book/bk-gamma",
      "nitrosonic/book/bk-multi",
      "nitrosonic/book/bk-nine",
      "nitrosonic/book/bk-second",
      "nitrosonic/book/bk-tail",
      "nitrosonic/book/bk-test",
    )
    // The two orders are asserted to *differ*, not merely each to be right: one `sortedBy` shared
    // by both shelves would satisfy either list on its own.
    assertThat(books).isNotEqualTo(childIds(BrowseSurfaces.HINT_CAR, "nitrosonic/continue"))
    assertThat(childTitles(BrowseSurfaces.HINT_CAR, "nitrosonic/books")).containsExactly(
      "Alpha Book", "Beta Book", "Empty Book", "Gamma Book", "Multi Part Book",
      "Ninth Book", "Second Book", "Tail Book", "Test Book",
    )
    // The author, from the album row, with `BrowseText`'s fallback where there is none. Asserted at
    // two values so "the subtitle is the author" is not satisfied by a constant.
    assertThat(childTitles(BrowseSurfaces.HINT_CAR, "nitrosonic/books") { subtitleOf() }.take(3))
      .containsExactly("Eve Reader · 1 min left", "Fay Speaker · 2 min left", "Unknown artist")
  }

  @Test
  fun aBookCarriesTheCompletionExtrasACarDrawsItsProgressPipFrom() {
    val books = children(BrowseSurfaces.HINT_CAR, "nitrosonic/books")

    // All three statuses appear, in a known order, so no single constant satisfies this.
    assertThat(books.map { requireNotNull(it.mediaMetadata.extras).getInt(BrowseExtras.COMPLETION_STATUS) })
      .containsExactly(
        BrowseExtras.STATUS_PARTIALLY_PLAYED,
        BrowseExtras.STATUS_PARTIALLY_PLAYED,
        BrowseExtras.STATUS_NOT_PLAYED,
        BrowseExtras.STATUS_PARTIALLY_PLAYED,
        BrowseExtras.STATUS_PARTIALLY_PLAYED,
        BrowseExtras.STATUS_NOT_PLAYED,
        BrowseExtras.STATUS_PARTIALLY_PLAYED,
        BrowseExtras.STATUS_FULLY_PLAYED,
        BrowseExtras.STATUS_PARTIALLY_PLAYED,
      )
    // "The key is present" and "the other key is absent" are different claims, and the second is
    // the one that proves the branch in `BrowseExtras.forNode`.
    assertThat(
      books.map { requireNotNull(it.mediaMetadata.extras).containsKey(BrowseExtras.COMPLETION_PERCENTAGE) },
    ).containsExactly(true, true, false, true, true, false, true, false, true)
    // Six distinct fractions: a percentage that was one constant passes both assertions above.
    assertThat(
      books
        .map { requireNotNull(it.mediaMetadata.extras) }
        .filter { it.containsKey(BrowseExtras.COMPLETION_PERCENTAGE) }
        .map { it.getDouble(BrowseExtras.COMPLETION_PERCENTAGE) },
    ).containsExactly(0.55, 0.2, 0.3, 0.5, 0.25, 0.2)
  }

  @Test
  fun anUnheardShelfCarriesNoPercentageAtAll() {
    // The same tree with the progress rows withheld. Without this, "only a partially played item
    // carries a percentage" is observed at one value of the branch and the `NOT_PLAYED` arm is
    // reached by exactly one book.
    val unheard = BrowseGraph.create(context, withProgress = false)
    val unheardCallback = unheard.callback(context)
    try {
      val nodes = runCatchingBrowse(unheardCallback)
      assertThat(nodes.map { requireNotNull(it.mediaMetadata.extras).getInt(BrowseExtras.COMPLETION_STATUS) })
        .isNotEmpty
        .allSatisfy { assertThat(it).isEqualTo(BrowseExtras.STATUS_NOT_PLAYED) }
      assertThat(
        nodes.map { requireNotNull(it.mediaMetadata.extras).containsKey(BrowseExtras.COMPLETION_PERCENTAGE) },
      ).isNotEmpty.allSatisfy { assertThat(it).isFalse }
      // And the Continue shelf is empty rather than absent: nothing has been started.
      assertThat(childIdsOf(unheardCallback, "nitrosonic/continue")).isEmpty()
    } finally {
      unheardCallback.release()
      unheard.close()
    }
  }

  @Test
  fun aMultiFileBooksChildrenAreItsPartsInOrderUnderTheirBareServerIds() {
    // A track's mediaId is the **bare** server id with no `nitrosonic/` prefix, so that Android Auto's
    // now-playing highlight -- which compares the row's id with the session's current item -- keeps
    // working. Asserted here rather than only in `BrowseIdTest`, because this is the wire.
    assertThat(childIds(BrowseSurfaces.HINT_CAR, "nitrosonic/book/bk-test"))
      .containsExactly("bk-test-p1", "bk-test-p2", "bk-test-p3")
    assertThat(childTitles(BrowseSurfaces.HINT_CAR, "nitrosonic/book/bk-test", { subtitleOf() }))
      .containsExactly("Part 1 of 3", "Part 2 of 3", "Part 3 of 3")
  }

  @Test
  fun aPlayableLeafIsNotAFolderRatherThanAnEmptyOne() {
    // The distinction `BrowseTreeRepository.children` returns `null` for, and the one this suite
    // could not see until a surviving mutation said so: replacing that `null` with `emptyList()`
    // left every assertion in this file green, because the only leaf being asked about was asked
    // through `getItem`. A shuffle row and a track are the two playable leaves the tree serves, and
    // "there is nothing inside this" is a *wrong* answer for both -- a car renders an empty folder,
    // not a row it can play.
    assertThat(childrenResult(hint = null, parentId = "nitrosonic/shuffle/1").resultCode)
      .isNotEqualTo(LibraryResult.RESULT_SUCCESS)
    assertThat(childrenResult(hint = null, parentId = "bk-test-p1").resultCode)
      .isNotEqualTo(LibraryResult.RESULT_SUCCESS)
    // And the control: the same call on something that *is* a folder succeeds, so the two
    // assertions above are not satisfied by a callback that refuses everything.
    assertThat(childrenResult(hint = null, parentId = "nitrosonic/books").resultCode)
      .isEqualTo(LibraryResult.RESULT_SUCCESS)
  }

  @Test
  fun aMusicAlbumIsNotABookHoweverItsIdIsSpelled() {
    // `BrowseId.Book` and `BrowseId.Album` are two spellings of the same server album id, and the
    // *only* thing that separates a book from a record is the library the user tagged (spec section
    // 4 -- Navidrome reports no audiobook flag at all). A controller that guessed the book spelling
    // for a music album must be refused, not answered with the album.
    assertThat(childrenResult(hint = null, parentId = "nitrosonic/book/al-abbey").resultCode)
      .isNotEqualTo(LibraryResult.RESULT_SUCCESS)
    assertThat(awaitResult(browser(null)) { it.getItem("nitrosonic/book/al-abbey") }.resultCode)
      .isNotEqualTo(LibraryResult.RESULT_SUCCESS)
    // The control, so the two above are not satisfied by a tree that refuses `al-abbey` outright.
    assertThat(childrenResult(hint = null, parentId = "nitrosonic/album/al-abbey").resultCode)
      .isEqualTo(LibraryResult.RESULT_SUCCESS)
  }

  @Test
  fun aBookFinishedOnAnEarlierFileIsStillOnTheContinueShelf() {
    // `bk-gamma` has a finished row on part one of two. "Finished" is a fact about the *book*, and
    // reading it off whichever row happens to be most recent takes a part-heard book off the shelf
    // the first time a chapter runs out -- a defect that survives every other assertion here,
    // measured, because no other book in the fixture is finished anywhere but its last file.
    val books = children(BrowseSurfaces.HINT_CAR, "nitrosonic/books")
    val gamma = books.single { it.mediaId == "nitrosonic/book/bk-gamma" }
    val tail = books.single { it.mediaId == "nitrosonic/book/bk-tail" }

    assertThat(requireNotNull(gamma.mediaMetadata.extras).getInt(BrowseExtras.COMPLETION_STATUS))
      .isEqualTo(BrowseExtras.STATUS_PARTIALLY_PLAYED)
    // The pair: same finished flag, different file position within the book, different answer.
    assertThat(requireNotNull(tail.mediaMetadata.extras).getInt(BrowseExtras.COMPLETION_STATUS))
      .isEqualTo(BrowseExtras.STATUS_FULLY_PLAYED)
    assertThat(childIds(BrowseSurfaces.HINT_CAR, "nitrosonic/continue"))
      .contains("nitrosonic/book/bk-gamma")
      .doesNotContain("nitrosonic/book/bk-tail")
  }

  @Test
  fun aBooksPositionComesFromItsMostRecentlyWrittenFileNotItsFirst() {
    // `bk-test` carries two rows: part one at 90 s written earlier, part two at 20 s written later.
    // The book position is part one's whole 100 s plus 20 s = 120 s of 600 s, i.e. 0.2 -- and the
    // wrong rule (take the first row) answers 90 s and 0.15. `bk-alpha` is the tie: two rows in the
    // same millisecond, resolved to the later file, 110 s of 200 s.
    val books = children(BrowseSurfaces.HINT_CAR, "nitrosonic/books")
    fun fractionOf(id: String) =
      requireNotNull(books.single { it.mediaId == id }.mediaMetadata.extras)
        .getDouble(BrowseExtras.COMPLETION_PERCENTAGE)

    assertThat(listOf(fractionOf("nitrosonic/book/bk-test"), fractionOf("nitrosonic/book/bk-alpha")))
      .containsExactly(0.2, 0.55)
  }

  @Test
  fun aOneFileBookIsNotAFolderRatherThanAnEmptyOne() {
    // "Not a folder" and "an empty folder" read differently in a car, and only an error result can
    // say the first. `bk-tail` has one file; `bk-nine` has two and must still open.
    assertThat(childrenResult(hint = null, parentId = "nitrosonic/book/bk-tail").resultCode)
      .isNotEqualTo(LibraryResult.RESULT_SUCCESS)
    assertThat(childIds(hint = null, parentId = "nitrosonic/book/bk-nine"))
      .containsExactly("bk-nine-p1", "bk-nine-p2")
  }

  // ---- music, and the scoping rule -------------------------------------------------------------

  @Test
  fun theAlbumsTabOffersShuffleFirstAndThenOnlyMusicLibraryAlbums() {
    // Spec section 4's scoping rule, as an exact ordered list. Every audiobook in the fixture is
    // also an album row in the mirror, so a tree that asked every library instead of only the Music
    // ones would put eight books in this list and fail here.
    assertThat(childIds(BrowseSurfaces.HINT_CAR, "nitrosonic/albums")).containsExactly(
      "nitrosonic/shuffle/1",
      "nitrosonic/album/al-abbey",
      "nitrosonic/album/al-hunky",
      "nitrosonic/album/al-revolver",
    )
    assertThat(childTitles(BrowseSurfaces.HINT_CAR, "nitrosonic/albums").first())
      .isEqualTo("Shuffle Music")
  }

  @Test
  fun thePlaylistsWithMusicInThemAreOneFolderOnTheAlbumsTab() {
    // One of music, one of a book and nothing else, one of both.
    graph.havePlaylists(
      "Running" to listOf("tr-r1", "tr-a2"),
      "Bedtime" to listOf("bk-multi-p1"),
      "Mixed" to listOf("bk-multi-p2", "tr-h1"),
    )

    assertThat(childIds(BrowseSurfaces.HINT_CAR, "nitrosonic/albums")).startsWith(
      "nitrosonic/shuffle/1",
      "nitrosonic/playlists",
      "nitrosonic/album/al-abbey",
    )
    assertThat(childIds(BrowseSurfaces.HINT_CAR, "nitrosonic/playlists"))
      .containsExactly("nitrosonic/playlist/pl-running", "nitrosonic/playlist/pl-mixed")
    assertThat(childTitles(BrowseSurfaces.HINT_CAR, "nitrosonic/playlists"))
      .containsExactly("Running", "Mixed")
    // Playable and closed: see `BrowseId.Playlist`.
    assertThat(childrenResult(hint = null, parentId = "nitrosonic/playlist/pl-running").resultCode)
      .isNotEqualTo(LibraryResult.RESULT_SUCCESS)
  }

  @Test
  fun playlistsOfOneFolderAreOneRowInTheCar() {
    graph.havePlaylists(
      "one/Series/One" to listOf("tr-r1"),
      "two" to listOf("tr-a2"),
      "one/Series/Two" to listOf("tr-h1"),
    )

    assertThat(childIds(BrowseSurfaces.HINT_CAR, "nitrosonic/playlists"))
      .containsExactly("nitrosonic/playlist-folder/one", "nitrosonic/playlist/pl-two")
    assertThat(childIds(BrowseSurfaces.HINT_CAR, "nitrosonic/playlist-folder/one"))
      .containsExactly("nitrosonic/playlist-folder/one/Series")
    assertThat(childTitles(BrowseSurfaces.HINT_CAR, "nitrosonic/playlist-folder/one/Series"))
      .containsExactly("One", "Two")
    val title = awaitResult(browser(null)) { it.getItem("nitrosonic/playlist-folder/one/Series") }
      .value?.mediaMetadata?.title?.toString()
    assertThat(title).isEqualTo("Series")
    assertThat(childrenResult(hint = null, parentId = "nitrosonic/playlist-folder/gone").resultCode)
      .isNotEqualTo(LibraryResult.RESULT_SUCCESS)
  }

  @Test
  fun getItemAnswersForThePlaylistsAndRefusesOneThatIsNotOffered() {
    assertThat(awaitResult(browser(null)) { it.getItem("nitrosonic/playlists") }.resultCode)
      .isNotEqualTo(LibraryResult.RESULT_SUCCESS)

    graph.havePlaylists("Running" to listOf("tr-r1"), "Bedtime" to listOf("bk-multi-p1"))

    val titles = listOf("nitrosonic/playlists", "nitrosonic/playlist/pl-running").map { id ->
      awaitResult(browser(null)) { it.getItem(id) }.value?.mediaMetadata?.title?.toString()
    }
    assertThat(titles).containsExactly("Playlists", "Running")
    assertThat(awaitResult(browser(null)) { it.getItem("nitrosonic/playlist/pl-bedtime") }.resultCode)
      .isNotEqualTo(LibraryResult.RESULT_SUCCESS)
  }

  @Test
  fun theArtistsTabHoldsOnlyMusicLibraryArtists() {
    // The audiobook library carries an artist row of its own (`ar-narrator`), so this is an
    // assertion about a row that exists and is excluded rather than about one that was never there.
    assertThat(childIds(hint = null, parentId = "nitrosonic/artists"))
      .containsExactly("nitrosonic/artist/ar-bowie", "nitrosonic/artist/ar-beatles")
  }

  @Test
  fun anArtistsChildrenAreThatArtistsAlbumsAndNobodyElses() {
    assertThat(childIds(hint = null, parentId = "nitrosonic/artist/ar-beatles"))
      .containsExactly("nitrosonic/album/al-abbey", "nitrosonic/album/al-revolver")
    assertThat(childIds(hint = null, parentId = "nitrosonic/artist/ar-bowie"))
      .containsExactly("nitrosonic/album/al-hunky")
    // An artist that exists only in the audiobook library is not reachable at all.
    assertThat(childrenResult(hint = null, parentId = "nitrosonic/artist/ar-narrator").resultCode)
      .isNotEqualTo(LibraryResult.RESULT_SUCCESS)
  }

  @Test
  fun anAudiobookLibraryIsNotOfferedAShuffleRow() {
    // Spec section 1, over real IPC: shuffle must never be able to pull a chapter into a music
    // session, and on a surface with no UI that is the absence of a row.
    val musicIds = childIds(hint = null, parentId = "nitrosonic/library/1")
    val bookIds = childIds(hint = null, parentId = "nitrosonic/library/2")

    assertThat(musicIds.first()).isEqualTo("nitrosonic/shuffle/1")
    assertThat(bookIds.filter { it.startsWith("nitrosonic/shuffle/") }).isEmpty()
    assertThat(bookIds).hasSize(9)
  }

  @Test
  fun anAlbumsChildrenAreItsTracksInDiscAndTrackOrder() {
    // Deliberately not alphabetical in the fixture: sorted by title this would be
    // "Come Together", "Oh! Darling", "Something".
    assertThat(childTitles(hint = null, parentId = "nitrosonic/album/al-abbey"))
      .containsExactly("Come Together", "Something", "Oh! Darling")
  }

  // ---- getItem -------------------------------------------------------------------------------

  @Test
  fun getItemAnswersForAKnownNodeAndRefusesAnUnknownOne() {
    val books = awaitResult(browser(null)) { it.getItem("nitrosonic/books") }
    val root = awaitResult(browser(null)) { it.getItem("nitrosonic/root") }
    val shuffle = awaitResult(browser(null)) { it.getItem("nitrosonic/shuffle/1") }
    val nonsense = awaitResult(browser(null)) { it.getItem("nitrosonic/nosuchkind/1") }
    val bookLibraryShuffle = awaitResult(browser(null)) { it.getItem("nitrosonic/shuffle/2") }
    val missingAlbum = awaitResult(browser(null)) { it.getItem("nitrosonic/album/al-nope") }

    assertThat(books.resultCode).isEqualTo(LibraryResult.RESULT_SUCCESS)
    assertThat(books.value?.mediaMetadata?.title?.toString()).isEqualTo("Books")
    assertThat(root.value?.mediaId).isEqualTo("nitrosonic/root")
    assertThat(shuffle.value?.mediaMetadata?.title?.toString()).isEqualTo("Shuffle Music")
    // Three different failures, so "refuses" is not one constant: an id that names no kind, an id
    // that names a real kind but no existing row, and an id whose row exists but whose *node* does
    // not (an audiobook library has no shuffle).
    assertThat(nonsense.resultCode).isNotEqualTo(LibraryResult.RESULT_SUCCESS)
    assertThat(bookLibraryShuffle.resultCode).isNotEqualTo(LibraryResult.RESULT_SUCCESS)
    assertThat(missingAlbum.resultCode).isNotEqualTo(LibraryResult.RESULT_SUCCESS)
  }

  @Test
  fun getItemAnswersForABareTrackIdTheWayAPersistedRecentSendsItBack() {
    // A track id has no `nitrosonic/` prefix at all (see `BrowseId.Track`), so this is also the
    // assertion that `onGetItem` does not require one -- the id a car stored last week comes back
    // exactly like this.
    val part = awaitResult(browser(null)) { it.getItem("bk-test-p2") }
    val missing = awaitResult(browser(null)) { it.getItem("no-such-song") }

    assertThat(part.resultCode).isEqualTo(LibraryResult.RESULT_SUCCESS)
    assertThat(part.value?.mediaId).isEqualTo("bk-test-p2")
    assertThat(part.value?.mediaMetadata?.title?.toString()).isEqualTo("Test Book Part 2")
    // 200 s, i.e. that part's own duration and not the book's.
    assertThat(part.value?.mediaMetadata?.durationMs).isEqualTo(200_000L)
    assertThat(missing.resultCode).isNotEqualTo(LibraryResult.RESULT_SUCCESS)
  }

  @Test
  fun getItemAndGetChildrenAgreeOnWhatANodeLooksLike() {
    // Two construction paths for one node is how a row's title in a list comes to differ from its
    // title on its own screen. `BrowseTreeRepository.node` builds through the same functions the
    // parent's children came from; this is the assertion that keeps it that way.
    val fromList = children(hint = null, parentId = "nitrosonic/books").single { it.mediaId == "nitrosonic/book/bk-test" }
    val onItsOwn = requireNotNull(awaitResult(browser(null)) { it.getItem("nitrosonic/book/bk-test") }.value)

    assertThat(onItsOwn.mediaId).isEqualTo(fromList.mediaId)
    assertThat(onItsOwn.mediaMetadata.title?.toString()).isEqualTo(fromList.mediaMetadata.title?.toString())
    assertThat(onItsOwn.subtitleOf()).isEqualTo(fromList.subtitleOf())
    assertThat(onItsOwn.mediaMetadata.durationMs).isEqualTo(fromList.mediaMetadata.durationMs)
    assertThat(requireNotNull(onItsOwn.mediaMetadata.extras).getInt(BrowseExtras.COMPLETION_STATUS))
      .isEqualTo(requireNotNull(fromList.mediaMetadata.extras).getInt(BrowseExtras.COMPLETION_STATUS))
  }

  @Test
  fun theLibrariesTabIsThePhoneOnlyPickerOfEveryLibraryWhateverItsRole() {
    // The one root child no car or watch is offered, and the only node in the tree that is *not*
    // scoped by role: it exists so a user can see the tagging they chose.
    assertThat(childIds(hint = null, parentId = "nitrosonic/libraries"))
      .containsExactly("nitrosonic/library/1", "nitrosonic/library/2")
    assertThat(childTitles(hint = null, parentId = "nitrosonic/libraries"))
      .containsExactly("Music", "Audiobooks")
    assertThat(childTitles(hint = null, parentId = "nitrosonic/libraries") { subtitleOf() })
      .containsExactly("Music", "Audiobooks")
  }

  @Test
  fun aMusicOnlyInstallIsOfferedNoBookTabsAtAll() {
    // The other value of `BrowseTree.root`'s `hasAudiobooks`, end to end. Without it, "the root
    // offers Continue and Books" is observed at exactly one input and a root that offered them
    // unconditionally would pass every other test in this file.
    val musicOnly = BrowseGraph.create(context, withAudiobooks = false)
    val musicOnlyCallback = musicOnly.callback(context)
    try {
      assertThat(childIdsOf(musicOnlyCallback, "nitrosonic/root"))
        .containsExactly("nitrosonic/albums", "nitrosonic/artists", "nitrosonic/libraries")
      assertThat(childIdsOf(musicOnlyCallback, "nitrosonic/books")).isEmpty()
      assertThat(childIdsOf(musicOnlyCallback, "nitrosonic/continue")).isEmpty()
    } finally {
      musicOnlyCallback.release()
      musicOnly.close()
    }
  }

  @Test
  fun getItemAnswersForEveryKindOfNodeTheTreeServes() {
    // One assertion over every `BrowseId` arm `onGetItem` can be handed, so an arm that fell
    // through to another -- or to the root -- fails here rather than showing a driver the wrong
    // screen title. Titles, not just result codes: two arms that both "succeed" are not two arms.
    val ids = listOf(
      "nitrosonic/root",
      "nitrosonic/continue",
      "nitrosonic/books",
      "nitrosonic/albums",
      "nitrosonic/artists",
      "nitrosonic/libraries",
      "nitrosonic/library/2",
      "nitrosonic/shuffle/1",
      "nitrosonic/album/al-abbey",
      "nitrosonic/artist/ar-bowie",
      "nitrosonic/book/bk-test",
      "bk-test-p1",
    )

    assertThat(ids.map { id -> awaitResult(browser(null)) { it.getItem(id) }.value?.mediaId })
      .isEqualTo(ids)
    assertThat(
      ids.map { id ->
        awaitResult(browser(null)) { it.getItem(id) }.value?.mediaMetadata?.title?.toString()
      },
    ).containsExactly(
      "Nitrosonic",
      "Continue",
      "Books",
      "Albums",
      "Artists",
      "Libraries",
      "Audiobooks",
      "Shuffle Music",
      "Abbey Road",
      "David Bowie",
      "Test Book",
      "Test Book Part 1",
    )
  }

  @Test
  fun aParentThatNamesARealKindButNoExistingRowIsRefused() {
    // The other half of "refuses an unknown id": these three all decode perfectly well, and there
    // is simply nothing behind them. A tree that answered them with an empty folder -- or with
    // whatever the first library/album/artist happened to be -- passes every other test here.
    assertThat(
      listOf("nitrosonic/library/99", "nitrosonic/album/al-nope", "nitrosonic/artist/ar-nope").map {
        childrenResult(hint = null, parentId = it).resultCode
      },
    ).isNotEmpty.allSatisfy { assertThat(it).isNotEqualTo(LibraryResult.RESULT_SUCCESS) }
    assertThat(
      listOf("nitrosonic/library/99", "nitrosonic/artist/ar-nope", "nitrosonic/shuffle/99").map { id ->
        awaitResult(browser(null)) { it.getItem(id) }.resultCode
      },
    ).isNotEmpty.allSatisfy { assertThat(it).isNotEqualTo(LibraryResult.RESULT_SUCCESS) }
  }

  @Test
  fun theRootHasNoNodeOfItsOwnAndTheCallbackBuildsItInstead() {
    // `BrowseTreeRepository.node` answers `null` for the root on purpose -- it is the one node the
    // tree does not build from a parent's children, because it has no parent. Asserted against the
    // repository directly, since `onGetItem` short-circuits before reaching it, and asserted
    // alongside the browser's answer so the two halves of that split are visible together.
    assertThat(runBlocking { graph.treeRepository.node(BrowseId.Root, BrowseSurface.PHONE) }).isNull()
    assertThat(awaitResult(browser(null)) { it.getItem("nitrosonic/root") }.value?.mediaId)
      .isEqualTo("nitrosonic/root")
  }

  @Test
  fun artworkThatCannotBeResolvedLeavesTheRowWithoutOneRatherThanFailingTheFolder() {
    // A server that is not configured throws where the URL is built. A car asking for the Albums
    // tab must still get the Albums tab.
    graph.artSource.failingArtIds += "cov-al-hunky"
    val items = children(hint = null, parentId = "nitrosonic/albums")

    assertThat(items.map(MediaItem::mediaId)).containsExactly(
      "nitrosonic/shuffle/1",
      "nitrosonic/album/al-abbey",
      "nitrosonic/album/al-hunky",
      "nitrosonic/album/al-revolver",
    )
    assertThat(items.map { it.mediaMetadata.artworkUri?.toString() }).containsExactly(
      null,
      "http://art.invalid/cov-al-abbey/512",
      null,
      "http://art.invalid/cov-al-revolver/512",
    )
  }

  @Test
  fun anAudiobookOnlyInstallIsOfferedNoMusicTabsAtAll() {
    // The mirror image of `aMusicOnlyInstallIsOfferedNoBookTabsAtAll`, and the input that makes
    // `hasMusic` a variable rather than a constant.
    val booksOnly = BrowseGraph.create(context, withMusic = false)
    val booksOnlyCallback = booksOnly.callback(context)
    try {
      assertThat(childIdsOf(booksOnlyCallback, "nitrosonic/root"))
        .containsExactly("nitrosonic/continue", "nitrosonic/books")
      assertThat(childIdsOf(booksOnlyCallback, "nitrosonic/albums")).isEmpty()
    } finally {
      booksOnlyCallback.release()
      booksOnly.close()
    }
  }

  @Test
  fun anUndecodableParentIsRefusedRatherThanTreatedAsTheRoot() {
    // `BrowseId.decode` answers `null` for an id this build does not recognise, and the callback
    // has to turn that into an error: returning the root's children instead would send a driver to
    // the top of the tree with no explanation. Three shapes, all of which decode to null.
    assertThat(
      listOf("nitrosonic/nosuchkind/1", "nitrosonic/library/+1", "nitrosonic/root/").map {
        childrenResult(hint = null, parentId = it).resultCode
      },
    ).isNotEmpty.allSatisfy { assertThat(it).isNotEqualTo(LibraryResult.RESULT_SUCCESS) }
  }

  @Test
  fun aRepositoryFailureBecomesAnErrorResultRatherThanASilentEmptyScreen() {
    // The `runCatching` arm, driven by a repository that really does throw: the database behind it
    // is closed. An exception escaping here is logged by Media3 and reaches a driver as a blank
    // list with nothing to chase, whereas an error result is rendered as an error.
    val doomed = BrowseGraph.create(context)
    val doomedCallback = doomed.callback(context)
    doomed.close()
    try {
      val result = doomedCallback
        .onGetChildren(session, ownController(), "nitrosonic/books", 0, Int.MAX_VALUE, null)
        .get(TIMEOUT_SECONDS, TimeUnit.SECONDS)

      assertThat(result.resultCode).isNotEqualTo(LibraryResult.RESULT_SUCCESS)
      assertThat(result.value).isNull()
    } finally {
      doomedCallback.release()
    }
  }

  // ---- paging --------------------------------------------------------------------------------

  @Test
  fun childrenArePagedAndThePagesTileTheList() {
    val all = childIds(hint = null, parentId = "nitrosonic/books")
    val firstPage = childIds(hint = null, parentId = "nitrosonic/books", page = 0, pageSize = 4)
    val secondPage = childIds(hint = null, parentId = "nitrosonic/books", page = 1, pageSize = 4)
    val lastPage = childIds(hint = null, parentId = "nitrosonic/books", page = 2, pageSize = 4)
    val pastEnd = childIds(hint = null, parentId = "nitrosonic/books", page = 9, pageSize = 4)

    assertThat(all).hasSize(9)
    assertThat(firstPage).isEqualTo(all.take(4))
    assertThat(secondPage).isEqualTo(all.drop(4).take(4))
    // Nine books at four a page, so the last page holds **one**: the short-tail case a
    // `subList(from, from + pageSize)` throws on rather than clamps.
    assertThat(lastPage).isEqualTo(all.drop(8))
    assertThat(pastEnd).isEmpty()
    assertThat(firstPage).isNotEqualTo(secondPage)
  }

  @Test
  fun aPageSizeOfIntMaxValueIsAnsweredRatherThanOverflowing() {
    // What a client that wants everything actually sends. Page 0 is the whole list; page 1 at that
    // size is where `page * pageSize` goes negative in Int arithmetic and `subList` throws inside
    // the future -- which a car renders as an unexplained empty screen either way, so the empty
    // list here is asserted alongside the full one rather than on its own.
    assertThat(childIds(hint = null, parentId = "nitrosonic/books", page = 0, pageSize = Int.MAX_VALUE))
      .hasSize(9)
    assertThat(childIds(hint = null, parentId = "nitrosonic/books", page = 1, pageSize = Int.MAX_VALUE))
      .isEmpty()
  }

  @Test
  fun artworkIsResolvedOncePerReturnedRowAndNotOncePerRowInTheFolder() {
    // Paging happens before artwork resolution. A host asking for three rows of eight pays for
    // three; the other ordering is eight cover-art URL builds per page turn, on a car's own
    // timeout. Counted through the source the tree actually calls.
    graph.artSource.coverArtCalls.clear()
    childIds(hint = null, parentId = "nitrosonic/books", page = 0, pageSize = 3)

    assertThat(graph.artSource.coverArtCalls).hasSize(3)
    assertThat(graph.artSource.coverArtCalls.map { it.first })
      .containsExactly("cov-bk-alpha", "cov-bk-beta", "cov-bk-empty")
  }

  @Test
  fun anItemsArtworkUriIsBuiltFromItsOwnCoverArtIdAtTheQueuesSize() {
    val uris = children(hint = null, parentId = "nitrosonic/albums")
      .map { it.mediaMetadata.artworkUri?.toString() }

    // The shuffle row has no cover art at all and must not acquire one; the three albums each get
    // their own. A mapping that passed a constant art id would fail on the second value.
    assertThat(uris).containsExactly(
      null,
      "http://art.invalid/cov-al-abbey/512",
      "http://art.invalid/cov-al-hunky/512",
      "http://art.invalid/cov-al-revolver/512",
    )
  }

  @Test
  fun theBrowseArtworkSizeIsTheQueuesOwn() {
    // `BrowseTreeRepository` cannot import `QueueRepository` -- `:core:media` depends on
    // `:core:database` and not the other way round -- so the constant is copied. This source set is
    // the only one that can see both, and a drift means two cover-art cache entries per album.
    assertThat(BrowseTreeRepository.ARTWORK_SIZE_PX).isEqualTo(QueueRepository.ARTWORK_SIZE_PX)
  }

  // ---- plumbing ------------------------------------------------------------------------------

  private fun browser(hint: String?): MediaBrowser {
    val hints = Bundle().apply { hint?.let { putString(BrowseSurfaces.HINT_KEY, it) } }
    val built = onMain {
      MediaBrowser.Builder(context, session.token).setConnectionHints(hints).buildAsync()
    }.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
    browsers += built
    return built
  }

  private fun childrenResult(
    hint: String?,
    parentId: String,
    page: Int = 0,
    pageSize: Int = Int.MAX_VALUE,
  ) = awaitResult(browser(hint)) { it.getChildren(parentId, page, pageSize, null) }

  private fun children(
    hint: String?,
    parentId: String,
    page: Int = 0,
    pageSize: Int = Int.MAX_VALUE,
  ): List<MediaItem> = childrenResult(hint, parentId, page, pageSize).value.orEmpty()

  private fun childIds(
    hint: String?,
    parentId: String,
    page: Int = 0,
    pageSize: Int = Int.MAX_VALUE,
  ) = children(hint, parentId, page, pageSize).map(MediaItem::mediaId)

  private fun childTitles(
    hint: String?,
    parentId: String,
    of: MediaItem.() -> String? = { mediaMetadata.title?.toString() },
  ) = children(hint, parentId).map(of)

  /** The same three calls, made against a second graph without going through a second session. */
  private fun runCatchingBrowse(other: NitrosonicLibraryCallback): List<MediaItem> =
    other.onGetChildren(session, ownController(), "nitrosonic/books", 0, Int.MAX_VALUE, null)
      .get(TIMEOUT_SECONDS, TimeUnit.SECONDS).value.orEmpty()

  private fun childIdsOf(other: NitrosonicLibraryCallback, parentId: String): List<String> =
    other.onGetChildren(session, ownController(), parentId, 0, Int.MAX_VALUE, null)
      .get(TIMEOUT_SECONDS, TimeUnit.SECONDS).value.orEmpty().map(MediaItem::mediaId)

  /**
   * A real `ControllerInfo` for this process, through Media3's own `@VisibleForTesting` factory --
   * the same one `DefaultSurfaceResolverTest` uses. Needed only by the two helpers above, which
   * drive a *second* graph's callback directly rather than standing up a second session for it.
   */
  private fun ownController() =
    androidx.media3.session.MediaSession.ControllerInfo.createTestOnlyControllerInfo(
      context.packageName,
      android.os.Process.myPid(),
      android.os.Process.myUid(),
      /* libraryVersion = */ 2,
      /* interfaceVersion = */ 2,
      /* isTrusted = */ true,
      Bundle.EMPTY,
      /* isPackageNameVerified = */ true,
    )

  private fun <T> awaitResult(
    browser: MediaBrowser,
    call: (MediaBrowser) -> ListenableFuture<LibraryResult<T>>,
  ): LibraryResult<T> =
    // Called on the main thread (Media3 controllers are thread-confined), awaited on the test
    // thread.
    onMain { call(browser) }.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)

  private fun awaitItem(
    browser: MediaBrowser,
    call: (MediaBrowser) -> ListenableFuture<LibraryResult<MediaItem>>,
  ) = requireNotNull(awaitResult(browser, call).value) { "no item returned" }

  private fun <T> onMain(block: () -> T): T {
    var result: Any? = null
    var thrown: Throwable? = null
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      runCatching(block).onSuccess { result = it }.onFailure { thrown = it }
    }
    thrown?.let { throw it }
    @Suppress("UNCHECKED_CAST")
    return result as T
  }

  private companion object {
    const val TIMEOUT_SECONDS = 30L

    fun MediaItem.subtitleOf(): String? = mediaMetadata.subtitle?.toString()
  }
}
