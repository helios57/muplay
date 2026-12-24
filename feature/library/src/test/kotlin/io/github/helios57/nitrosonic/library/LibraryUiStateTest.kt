package io.github.helios57.nitrosonic.library

import io.github.helios57.nitrosonic.database.AlbumSort
import io.github.helios57.nitrosonic.database.SyncFailure
import io.github.helios57.nitrosonic.model.Album
import io.github.helios57.nitrosonic.model.Artist
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.MusicLibrary
import io.github.helios57.nitrosonic.model.SearchResults
import io.github.helios57.nitrosonic.model.ShuffleResult
import io.github.helios57.nitrosonic.model.Song
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class LibraryUiStateTest {

  private val music = MusicLibrary(1, "Music", LibraryRole.MUSIC)
  private val books = MusicLibrary(2, "Audiobooks", LibraryRole.AUDIOBOOKS)

  private fun album(id: String, name: String, libraryId: Int) =
    Album(id, libraryId, name, "artist-1", "Test Artist", "al-$id", 3, 15)

  private fun song(id: String, title: String, libraryId: Int) =
    Song(id, libraryId, title, "album-1", "Test Album", "artist-1", "Test Artist", 1, null, 5, "mp3", null)

  private fun artist(id: String, name: String) = Artist(id, 1, name, null, 2)

  private fun found(
    query: String,
    songs: List<Song> = emptyList(),
    artists: List<Artist> = emptyList(),
    albums: List<Album> = emptyList(),
  ) = SearchAnswer(query, SearchResults(artists, albums, songs))

  private fun searching(query: String, search: SearchAnswer?, libraries: List<MusicLibrary> = listOf(music)) =
    libraryContent(
      libraries = libraries,
      selectedLibraryId = libraries.first().id,
      query = query,
      albums = listOf(album("a1", "On The Shelf", 1)),
      sort = AlbumSort.NAME,
      search = search,
      shuffle = null,
      notice = LibraryNotice.Idle,
    ) as LibraryUiState.Content

  @Test
  fun `no libraries at all is its own state, not an empty content screen`() {
    // "You have not finished setup" and "this library is empty" are different problems with
    // different fixes, and a screen that renders them identically strands the user.
    assertThat(
      libraryContent(
        libraries = emptyList(),
        selectedLibraryId = null,
        query = "",
        albums = emptyList(),
        sort = AlbumSort.NAME,
        search = null,
        shuffle = null,
        notice = LibraryNotice.Idle,
      ),
    ).isEqualTo(LibraryUiState.NoLibraries)
  }

  @Test
  fun `the first library is selected when nothing has been chosen`() {
    val state = libraryContent(
      libraries = listOf(music, books),
      selectedLibraryId = null,
      query = "",
      albums = listOf(album("a1", "Test Album", 1)),
      sort = AlbumSort.NAME,
      search = null,
      shuffle = null,
      notice = LibraryNotice.Idle,
    ) as LibraryUiState.Content

    assertThat(state.selectedLibraryId).isEqualTo(1)
    assertThat(state.albums.map { it.name }).containsExactly("Test Album")
  }

  @Test
  fun `a selection that no longer exists falls back to the first library`() {
    // A library removed on the server between one sync and the next would otherwise leave the
    // screen pointed at an id nothing matches, showing an empty list forever.
    val state = libraryContent(
      libraries = listOf(music, books),
      selectedLibraryId = 99,
      query = "",
      albums = emptyList(),
      sort = AlbumSort.NAME,
      search = null,
      shuffle = null,
      notice = LibraryNotice.Idle,
    ) as LibraryUiState.Content

    assertThat(state.selectedLibraryId).isEqualTo(1)
  }

  @Test
  fun `a non-blank query shows the search results instead of the full album list`() {
    val state = libraryContent(
      libraries = listOf(music),
      selectedLibraryId = 1,
      query = "book",
      albums = listOf(album("a1", "Test Album", 1)),
      sort = AlbumSort.NAME,
      search = found("book", albums = listOf(album("a2", "Booked", 1))),
      shuffle = null,
      notice = LibraryNotice.Idle,
    ) as LibraryUiState.Content

    assertThat(state.albums.map { it.name }).containsExactly("Booked")
    assertThat(state.query).isEqualTo("book")
  }

  @Test
  fun `a whitespace-only query is not a search`() {
    val state = libraryContent(
      libraries = listOf(music),
      selectedLibraryId = 1,
      query = "   ",
      albums = listOf(album("a1", "Test Album", 1)),
      sort = AlbumSort.NAME,
      search = found("   ", albums = listOf(album("a2", "Booked", 1))),
      shuffle = null,
      notice = LibraryNotice.Idle,
    ) as LibraryUiState.Content

    assertThat(state.albums.map { it.name }).containsExactly("Test Album")
    assertThat(state.found).isNull()
  }

  @Test
  fun `a shuffle result is carried through with its out-of-scope count`() {
    val state = libraryContent(
      libraries = listOf(music),
      selectedLibraryId = 1,
      query = "",
      albums = emptyList(),
      sort = AlbumSort.NAME,
      search = null,
      shuffle = ShuffleResult(listOf(song("s1", "Track 1", 1)), discardedOutOfScope = 2),
      notice = LibraryNotice.Idle,
    ) as LibraryUiState.Content

    assertThat(state.shuffled.map { it.title }).containsExactly("Track 1")
    // Surfaced rather than swallowed: a non-zero count means either a stale mirror or a server
    // whose scoping did not hold, and both are worth a user-visible line.
    assertThat(state.discardedOutOfScope).isEqualTo(2)
  }

  @Test
  fun `the library selector carries every library, exactly, in the order the mirror gave them`() {
    // N-2 (task-9-review.md). `LibraryScreen` renders `uiState.libraries.forEach { FilterChip(..) }`
    // -- that list *is* the Music/Audiobooks chip row, the only control a user has for choosing
    // which library to browse and shuffle, and the distinction this whole app exists to make.
    // Before review round 1 this field was asserted in no test at all: `libraries = emptyList()`
    // (the entire chip row deleted) and `libraries.reversed()` each left all 34 tests green.
    //
    // Two calls with the two libraries in opposite orders, because one call cannot discriminate:
    // `listOf(books, music)` alone is also what `sortedBy { it.name }` produces, and
    // `listOf(music, books)` alone is also what `sortedBy { it.id }` produces. Asserting both,
    // exactly and in order, is what no single sort, reversal or constant can satisfy at once.
    val asGiven = libraryContent(
      libraries = listOf(music, books),
      selectedLibraryId = 1,
      query = "",
      albums = emptyList(),
      sort = AlbumSort.NAME,
      search = null,
      shuffle = null,
      notice = LibraryNotice.Idle,
    ) as LibraryUiState.Content

    assertThat(asGiven.libraries).containsExactly(music, books)

    val theOtherWayRound = libraryContent(
      libraries = listOf(books, music),
      selectedLibraryId = 2,
      query = "",
      albums = emptyList(),
      sort = AlbumSort.NAME,
      search = null,
      shuffle = null,
      notice = LibraryNotice.Idle,
    ) as LibraryUiState.Content

    assertThat(theOtherWayRound.libraries).containsExactly(books, music)
  }

  @Test
  fun `shuffle order is the order the shuffle produced, not resorted`() {
    // N-5. Every shuffle fixture in this module held exactly one song, and `containsExactly` over
    // a one-element list cannot discriminate order -- so `shuffled = shuffle?.songs.orEmpty()`
    // becoming `.reversed()` passed. `Content.shuffled` is the play order the user reads under the
    // "Shuffled" heading, so its order is the value, not an incidental property of it.
    val state = libraryContent(
      libraries = listOf(music),
      selectedLibraryId = 1,
      query = "",
      albums = emptyList(),
      sort = AlbumSort.NAME,
      search = null,
      shuffle = ShuffleResult(
        listOf(song("s3", "Zebra", 1), song("s1", "Apple", 1), song("s2", "Mango", 1)),
        discardedOutOfScope = 0,
      ),
      notice = LibraryNotice.Idle,
    ) as LibraryUiState.Content

    // Neither alphabetical nor its reverse, so neither a stray sort nor a reversal survives.
    assertThat(state.shuffled.map { it.title }).containsExactly("Zebra", "Apple", "Mango")
  }

  @Test
  fun `search result order is preserved, not resorted`() {
    // N-5, the search half. The browse list's order is asserted by
    // `LibraryViewModelTest.album order from the mirror is preserved` and by the searching = false
    // fixtures here; the *searching* branch chooses a different list, and a sort applied to that
    // branch alone was invisible to every test in this module.
    val state = libraryContent(
      libraries = listOf(music),
      selectedLibraryId = 1,
      query = "a",
      albums = emptyList(),
      sort = AlbumSort.NAME,
      search = found(
        "a",
        albums = listOf(album("a1", "Zebra", 1), album("a2", "Apple", 1), album("a3", "Mango", 1)),
      ),
      shuffle = null,
      notice = LibraryNotice.Idle,
    ) as LibraryUiState.Content

    assertThat(state.albums.map { it.name }).containsExactly("Zebra", "Apple", "Mango")
  }

  @Test
  fun `a sync failure is rendered from its cause rather than flattened`() {
    val state = libraryContent(
      libraries = listOf(music),
      selectedLibraryId = 1,
      query = "",
      albums = listOf(album("a1", "Test Album", 1)),
      sort = AlbumSort.NAME,
      search = null,
      shuffle = null,
      notice = LibraryNotice.Failed(SyncFailure.ServerError(502)),
    ) as LibraryUiState.Content

    assertThat(state.syncMessage).contains("502")
  }

  @Test
  fun `a failure with a mirror on screen offers it, and one without never does`() {
    fun messageWith(albums: List<Album>) = (
      libraryContent(
        libraries = listOf(music),
        selectedLibraryId = 1,
        query = "",
        albums = albums,
        sort = AlbumSort.NAME,
        search = null,
        shuffle = null,
        notice = LibraryNotice.Failed(SyncFailure.Unreachable),
      ) as LibraryUiState.Content
      ).syncMessage

    assertThat(messageWith(listOf(album("a1", "Test Album", 1)))).contains("last synced")
    // The first run. There is no last synced library, so offering one is a false promise -- the
    // exact defect `LibraryUiState.Content`'s own KDoc forbids.
    assertThat(messageWith(emptyList())).doesNotContain("last synced")
  }

  @Test
  fun `a search that matches nothing does not claim the library is empty`() {
    val state = libraryContent(
      libraries = listOf(music),
      selectedLibraryId = 1,
      query = "brubeck",
      albums = listOf(album("a1", "Test Album", 1)),
      sort = AlbumSort.NAME,
      search = found("brubeck"),
      shuffle = null,
      notice = LibraryNotice.Idle,
    ) as LibraryUiState.Content

    assertThat(state.emptyReason).isEqualTo(LibraryEmptyReason.SearchNoMatch("brubeck"))
  }

  @Test
  fun `an empty mirror behind a failed sync blames the sync, not the library`() {
    val state = libraryContent(
      libraries = listOf(music),
      selectedLibraryId = 1,
      query = "",
      albums = emptyList(),
      sort = AlbumSort.NAME,
      search = null,
      shuffle = null,
      notice = LibraryNotice.Failed(SyncFailure.SignInRejected(40)),
    ) as LibraryUiState.Content

    assertThat(state.emptyReason)
      .isEqualTo(LibraryEmptyReason.SyncFailed(SyncFailure.SignInRejected(40)))
  }

  @Test
  fun `only a completed sync over an empty library reports it as empty`() {
    val state = libraryContent(
      libraries = listOf(music),
      selectedLibraryId = 1,
      query = "",
      albums = emptyList(),
      sort = AlbumSort.NAME,
      search = null,
      shuffle = null,
      notice = LibraryNotice.Idle,
    ) as LibraryUiState.Content

    assertThat(state.emptyReason).isEqualTo(LibraryEmptyReason.Empty)
  }

  @Test
  fun `a list with albums in it has no empty reason at all`() {
    val state = libraryContent(
      libraries = listOf(music),
      selectedLibraryId = 1,
      query = "",
      albums = listOf(album("a1", "Test Album", 1)),
      sort = AlbumSort.NAME,
      search = null,
      shuffle = null,
      notice = LibraryNotice.Idle,
    ) as LibraryUiState.Content

    assertThat(state.emptyReason).isNull()
  }

  @Test
  fun `an album in an audiobook library opens as a book, a music album as an album`() {
    // Browsing the audiobook library from the library tab used to open the music album screen --
    // no resume, no chapters, no speed -- for a book.
    val state = libraryContent(
      libraries = listOf(music, books),
      selectedLibraryId = 2,
      query = "",
      // `o1` names a library this account no longer has -- its role is unknown, so it opens as an
      // album rather than being guessed into the book player.
      albums = listOf(album("b1", "A Book", 2), album("a1", "An Album", 1), album("o1", "Orphan", 9)),
      sort = AlbumSort.NAME,
      search = null,
      shuffle = null,
      notice = LibraryNotice.Idle,
    )

    assertThat(state.opensAsBook("o1")).isFalse
    assertThat(state.opensAsBook("b1")).isTrue
    assertThat(state.opensAsBook("a1")).isFalse
    assertThat(state.opensAsBook("unknown")).isFalse
    assertThat(LibraryUiState.Loading.opensAsBook("b1")).isFalse
  }

  // ---- A search ---------------------------------------------------------------------------------

  @Test
  fun `a search shows the songs and the artists it found, not only the albums`() {
    // The reported defect: "we can't search titles". They were found and thrown away.
    val songs = listOf(song("s2", "Zebra", 1), song("s1", "Apple", 1))
    val artists = listOf(artist("ar2", "Zed"), artist("ar1", "Abba"))

    val state = searching("x", found("x", songs = songs, artists = artists))

    // The search's own order, which is best match first.
    assertThat(state.found).isEqualTo(FoundRows(songs, artists))
    assertThat(state.albums).isEmpty()
    assertThat(state.emptyReason).isNull()
  }

  @Test
  fun `the library stays on screen until the first answer is in`() {
    val state = searching("x", search = null)

    assertThat(state.albums.map { it.name }).containsExactly("On The Shelf")
    assertThat(state.found).isNull()
    assertThat(state.query).isEqualTo("x")
  }

  @Test
  fun `an empty answer names the search it answers, not the letter typed since`() {
    // Otherwise "xyz" matching nothing would claim the same of "xy" for as long as that search
    // takes, on the way back to something that does match.
    val state = searching("xy", found("xyz"))

    assertThat(state.emptyReason).isEqualTo(LibraryEmptyReason.SearchNoMatch("xyz"))
  }

  @Test
  fun `the letters beside the list are of what it is sorted by, and there are none for a date`() {
    val abba = album("a1", "Waterloo", 1).copy(artistName = "Abba")
    val nobody = album("a2", "Arrival", 1).copy(artistName = null)
    fun names(sort: AlbumSort) = (
      libraryContent(
        libraries = listOf(music),
        selectedLibraryId = 1,
        query = "",
        albums = listOf(abba, nobody),
        sort = sort,
        search = null,
        shuffle = null,
        notice = LibraryNotice.Idle,
      ) as LibraryUiState.Content
      ).shelfNames()

    assertThat(names(AlbumSort.NAME)).containsExactly("Waterloo", "Arrival")
    assertThat(names(AlbumSort.ARTIST)).containsExactly("Abba", "")
    assertThat(names(AlbumSort.RECENTLY_ADDED)).isEmpty()
    assertThat(names(AlbumSort.RECENTLY_PLAYED)).isEmpty()
  }

  @Test
  fun `each order has a name, and the button that changes it says which one is chosen`() {
    assertThat(AlbumSort.entries.map { it.label() })
      .containsExactly("Album name", "Artist", "Recently added", "Recently played")
    assertThat(sortedByLabel(AlbumSort.RECENTLY_ADDED)).isEqualTo("Sorted by: recently added")
  }

  @Test
  fun `a found chapter opens its book, and a found song does not`() {
    val answer = found("part", songs = listOf(song("c1", "Part One", 2), song("s1", "Party", 1)))

    val state = searching("part", answer, libraries = listOf(music, books))

    assertThat(state.bookOfFoundSong(0)).isEqualTo("album-1")
    assertThat(state.bookOfFoundSong(1)).isNull()
    assertThat(state.bookOfFoundSong(2)).isNull()
    assertThat(searching("", null).bookOfFoundSong(0)).isNull()
    assertThat(LibraryUiState.Loading.bookOfFoundSong(0)).isNull()
  }

  @Test
  fun `a found song can be queued, and a found chapter cannot`() {
    val answer = found("part", songs = listOf(song("c1", "Part One", 2), song("s1", "Party", 1)))

    val state = searching("part", answer, libraries = listOf(music, books))

    assertThat(state.found?.songs?.map(state::canQueue)).containsExactly(false, true)
  }

  @Test
  fun `the counts on a found artist and on the folded rows read as English`() {
    assertThat(albumCountLabel(1)).isEqualTo("1 album")
    assertThat(albumCountLabel(12)).isEqualTo("12 albums")
    assertThat(moreSongsLabel(1)).isEqualTo("Show 1 more song")
    assertThat(moreSongsLabel(45)).isEqualTo("Show 45 more songs")
    assertThat(moreArtistsLabel(1)).isEqualTo("Show 1 more artist")
    assertThat(moreArtistsLabel(2)).isEqualTo("Show 2 more artists")
  }
}
