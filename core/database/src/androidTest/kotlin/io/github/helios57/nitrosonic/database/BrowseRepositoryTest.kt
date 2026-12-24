package io.github.helios57.nitrosonic.database

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.database.dao.BrowseDao
import io.github.helios57.nitrosonic.database.entity.AlbumEntity
import io.github.helios57.nitrosonic.database.entity.ArtistEntity
import io.github.helios57.nitrosonic.database.entity.SongEntity
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import io.github.helios57.nitrosonic.network.SubsonicSourceFactory
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Not in the brief. `BrowseRepository`'s seven public methods are each a straight-line delegation
 * to `BrowseDao` (or, for [BrowseRepository.coverArtUrl], to `SubsonicSourceProvider`) plus a
 * `MirrorMapper` call -- exactly the shape Task 4's `LibraryRepository` had two live defects in: a
 * delegating method that discards its argument and hardcodes a value passes every test that never
 * observes the argument at more than one value.
 *
 * Every test below varies **exactly one** argument of the method it targets and holds every other
 * argument (and every other row in the mirror) fixed, so the only way the assertion can pass is if
 * that argument genuinely reached the DAO (or the source). The real, in-memory-Room `BrowseDao` is
 * used rather than a hand-written fake -- `BrowseDaoTest` already establishes that the DAO itself
 * discriminates correctly on every argument, so reusing it here isolates what this file is
 * actually testing: `BrowseRepository`'s own delegation, not SQLite's.
 *
 * `search`'s four positive tests all assert `.artists` and `.albums`, not only `.songs`: a review
 * found that every positive search test here originally seeded songs alone, so two of the three
 * `SearchResults` fields were only ever observed empty (the vacuous-observation defect this
 * project's own standard warns against) and a dropped `searchArtists`/`searchAlbums` delegation
 * left every gate in this repo green.
 */
@RunWith(AndroidJUnit4::class)
class BrowseRepositoryTest {

  private lateinit var db: NitrosonicDatabase
  private lateinit var dao: BrowseDao
  private lateinit var file: File
  private lateinit var dataStore: DataStore<Preferences>
  private lateinit var credentialStore: CredentialStore
  private lateinit var source: FakeSubsonicSource
  private lateinit var repository: BrowseRepository

  @Before
  fun setUp() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    db = Room.inMemoryDatabaseBuilder(context, NitrosonicDatabase::class.java).build()
    dao = db.browseDao()
    file = File(context.filesDir, "browse-repo-test-${System.nanoTime()}.preferences_pb")
    dataStore = PreferenceDataStoreFactory.create { file }
    credentialStore = CredentialStore(dataStore)
    source = FakeSubsonicSource()
    repository = BrowseRepository(
      browseDao = dao,
      sourceProvider = SubsonicSourceProvider(
        credentialStore = credentialStore,
        factory = SubsonicSourceFactory { source },
      ),
    )
  }

  @After
  fun tearDown() = runTest {
    credentialStore.clear()
    file.delete()
    db.close()
  }

  private fun artist(id: String, name: String, libraryId: Int) =
    ArtistEntity(id, libraryId, name, coverArtId = null, albumCount = 1, sortName = name.lowercase())

  private fun album(id: String, name: String, libraryId: Int, artistId: String? = "artist-1") =
    AlbumEntity(id, libraryId, artistId, name, "Test Artist", null, 1, 5, name.lowercase())

  private fun song(id: String, title: String, libraryId: Int, albumId: String?, track: Int? = 1) =
    SongEntity(id, libraryId, albumId, "artist-1", title, "Test Album", "Test Artist", track, null, 5, "mp3", null, title.lowercase())

  // Rebuilt rather than `copy`d: `searchText` is derived when a row is constructed, and a copy
  // would keep the one it was made with.
  private fun AlbumEntity.by(artist: String) =
    AlbumEntity(id, libraryId, artistId, name, artist, null, 1, 5, sortName)

  private fun SongEntity.by(artist: String, album: String) =
    SongEntity(id, libraryId, albumId, artistId, title, album, artist, 1, null, 5, "mp3", null, sortTitle)

  private suspend fun signIn() =
    credentialStore.save(SubsonicCredentials("http://localhost:4533", "admin", "testpass"))

  // ---- artists(libraryId) --------------------------------------------------------------------

  @Test
  fun artistsPassesTheLibraryIdThroughToTheDao() = runTest {
    dao.replaceLibraryContents(1, listOf(artist("a1", "Library One Artist", 1)), emptyList(), emptyList())
    dao.replaceLibraryContents(2, listOf(artist("a2", "Library Two Artist", 2)), emptyList(), emptyList())

    assertThat(repository.artists(1).first().map { it.name }).containsExactly("Library One Artist")
    assertThat(repository.artists(2).first().map { it.name }).containsExactly("Library Two Artist")
  }

  // ---- albums(libraryId) ---------------------------------------------------------------------

  @Test
  fun albumsPassesTheLibraryIdThroughToTheDao() = runTest {
    dao.replaceLibraryContents(1, emptyList(), listOf(album("al1", "Library One Album", 1)), emptyList())
    dao.replaceLibraryContents(2, emptyList(), listOf(album("al2", "Library Two Album", 2)), emptyList())

    assertThat(repository.albums(1).first().map { it.name }).containsExactly("Library One Album")
    assertThat(repository.albums(2).first().map { it.name }).containsExactly("Library Two Album")
  }

  // ---- albumsByArtist(libraryId, artistId) -----------------------------------------------------

  @Test
  fun albumsByArtistPassesTheArtistIdThroughToTheDao() = runTest {
    dao.replaceLibraryContents(
      1,
      emptyList(),
      listOf(
        album("al1", "First Artist's Album", 1, artistId = "artist-a"),
        album("al2", "Second Artist's Album", 1, artistId = "artist-b"),
      ),
      emptyList(),
    )

    assertThat(repository.albumsByArtist(1, "artist-a").first().map { it.name })
      .containsExactly("First Artist's Album")
    assertThat(repository.albumsByArtist(1, "artist-b").first().map { it.name })
      .containsExactly("Second Artist's Album")
  }

  /**
   * N-8: Navidrome artist ids are global, so `artistId` alone cannot scope by library -- the same
   * artist id can genuinely exist in two libraries, and only `libraryId` decides which library's
   * album list this call returns. Varies `libraryId` only, holding the shared `artistId` fixed,
   * so a build that forwarded `artistId` but dropped or hardcoded `libraryId` fails this test even
   * though it would still pass `albumsByArtistPassesTheArtistIdThroughToTheDao` above.
   */
  @Test
  fun albumsByArtistPassesTheLibraryIdThroughToTheDao() = runTest {
    dao.replaceLibraryContents(
      1,
      listOf(artist("shared", "Shared Artist", 1)),
      listOf(album("al1", "Library One Album", 1, artistId = "shared")),
      emptyList(),
    )
    dao.replaceLibraryContents(
      2,
      listOf(artist("shared", "Shared Artist", 2)),
      listOf(album("al2", "Library Two Album", 2, artistId = "shared")),
      emptyList(),
    )

    assertThat(repository.albumsByArtist(1, "shared").first().map { it.name })
      .containsExactly("Library One Album")
    assertThat(repository.albumsByArtist(2, "shared").first().map { it.name })
      .containsExactly("Library Two Album")
  }

  // ---- albums(libraryId, sort) -----------------------------------------------------------------

  @Test
  fun albumsComeInTheOrderThatWasChosen() = runTest {
    val a = album("a", "Aurora", 1).copy(artistName = "Zed", addedAtEpochMs = 1)
    val b = album("b", "Borealis", 1).copy(artistName = "Ann", addedAtEpochMs = 3)
    val c = album("c", "Comet", 1).copy(artistName = "Moe", addedAtEpochMs = 2)
    dao.replaceLibraryContents(
      1, emptyList(), listOf(a, b, c), listOf(song("s-a", "One", 1, "a"), song("s-c", "Two", 1, "c")),
    )
    // The other library's play is the newest, and must not decide anything here.
    dao.replaceLibraryContents(2, emptyList(), listOf(album("x", "Xenon", 2)), listOf(song("s-x", "X", 2, "x")))
    val plays = db.songPlayDao()
    plays.recordPlay("s-a", 10)
    plays.recordPlay("s-c", 20)
    plays.recordPlay("s-x", 30)

    suspend fun ids(sort: AlbumSort) = repository.albums(1, sort).first().map { it.id }
    assertThat(ids(AlbumSort.NAME)).containsExactly("a", "b", "c")
    assertThat(ids(AlbumSort.ARTIST)).containsExactly("b", "c", "a")
    assertThat(ids(AlbumSort.RECENTLY_ADDED)).containsExactly("b", "c", "a")
    assertThat(ids(AlbumSort.RECENTLY_PLAYED)).containsExactly("c", "a", "b")
  }

  // ---- One artist ------------------------------------------------------------------------------

  /** `ann` made album `own`; she is a guest on `sampler`, whose other song is not hers. */
  private suspend fun seedAnArtistWithAGuestAppearance() {
    dao.replaceLibraryContents(
      1,
      listOf(artist("ann", "Ann", 1)),
      listOf(album("own", "Own", 1, "ann"), album("sampler", "A Sampler", 1, "various"), album("other", "Other", 1, "bob")),
      listOf(
        song("own-2", "Second", 1, "own", track = 2).copy(artistId = "ann", artistName = "Ann"),
        song("own-1", "First", 1, "own", track = 1).copy(artistId = "ann feat bob", artistName = "Ann feat. Bob"),
        song("guest", "Guest", 1, "sampler", track = 7).copy(artistId = "ann", artistName = "Ann"),
        song("not-hers", "Not hers", 1, "sampler", track = 1).copy(artistId = "bob", artistName = "Bob"),
        song("bobs", "Bob's", 1, "other").copy(artistId = "bob", artistName = "Bob"),
      ),
    )
    dao.replaceLibraryContents(
      2, listOf(artist("ann", "Ann elsewhere", 2)), listOf(album("book", "Book", 2, "ann")),
      listOf(song("chapter", "Chapter", 2, "book").copy(artistId = "ann")),
    )
  }

  @Test
  fun anArtistsOwnAlbumsAndTheOnesTheyAreAGuestOnAreTwoLists() = runTest {
    seedAnArtistWithAGuestAppearance()

    assertThat(repository.albumsByArtist(1, "ann").first().map { it.id }).containsExactly("own")
    assertThat(repository.albumsFeaturing(1, "ann").first().map { it.id }).containsExactly("sampler")
    assertThat(repository.albumsFeaturing(2, "ann").first()).isEmpty()
  }

  @Test
  fun anArtistsSongsAreTheirAlbumsWholeAndOnlyTheirOwnFromASampler() = runTest {
    seedAnArtistWithAGuestAppearance()

    // By album name, then track: "A Sampler" before "Own".
    assertThat(repository.songsByArtist(1, "ann").map { it.id }).containsExactly("guest", "own-1", "own-2")
    assertThat(repository.songsByArtist(2, "ann").map { it.id }).containsExactly("chapter")
  }

  @Test
  fun anArtistWithNoAlbumOfTheirOwnStillHasAName() = runTest {
    seedAnArtistWithAGuestAppearance()

    assertThat(repository.artistName(1, "ann")).isEqualTo("Ann")
    assertThat(repository.artistName(2, "ann")).isEqualTo("Ann elsewhere")
    assertThat(repository.artistName(1, "ann feat bob")).isEqualTo("Ann feat. Bob")
    assertThat(repository.artistName(1, "nobody")).isNull()
  }

  // ---- songs(albumId) ------------------------------------------------------------------------

  @Test
  fun songsPassesTheAlbumIdThroughToTheDao() = runTest {
    dao.replaceLibraryContents(
      1,
      emptyList(),
      emptyList(),
      listOf(
        song("s1", "First Album's Song", 1, albumId = "al1"),
        song("s2", "Second Album's Song", 1, albumId = "al2"),
      ),
    )

    assertThat(repository.songs("al1").first().map { it.title }).containsExactly("First Album's Song")
    assertThat(repository.songs("al2").first().map { it.title }).containsExactly("Second Album's Song")
  }

  // ---- album(albumId) ------------------------------------------------------------------------

  @Test
  fun albumPassesTheAlbumIdThroughToTheDao() = runTest {
    dao.replaceLibraryContents(
      1,
      emptyList(),
      listOf(album("al1", "First Album", 1), album("al2", "Second Album", 1)),
      emptyList(),
    )

    assertThat(repository.album("al1")?.name).isEqualTo("First Album")
    assertThat(repository.album("al2")?.name).isEqualTo("Second Album")
  }

  @Test
  fun albumReturnsNullForAnUnknownId() = runTest {
    assertThat(repository.album("does-not-exist")).isNull()
  }

  // ---- search(libraryId, query, limit) --------------------------------------------------------

  @Test
  fun searchPassesTheLibraryIdThroughToTheDao() = runTest {
    dao.replaceLibraryContents(
      1,
      listOf(artist("ar1", "Shared", 1)),
      listOf(album("al1", "Shared", 1)),
      listOf(song("s1", "Shared Title", 1, albumId = "al1")),
    )
    dao.replaceLibraryContents(
      2,
      listOf(artist("ar2", "Shared", 2)),
      listOf(album("al2", "Shared", 2)),
      listOf(song("s2", "Shared Title", 2, albumId = "al2")),
    )

    val one = repository.search(1, "Shared", 10)
    assertThat(one.songs.map { it.id }).containsExactly("s1")
    assertThat(one.albums.map { it.id }).containsExactly("al1")
    assertThat(one.artists.map { it.id }).containsExactly("ar1")

    val two = repository.search(2, "Shared", 10)
    assertThat(two.songs.map { it.id }).containsExactly("s2")
    assertThat(two.albums.map { it.id }).containsExactly("al2")
    assertThat(two.artists.map { it.id }).containsExactly("ar2")
  }

  @Test
  fun searchPassesTheQueryThroughToTheDao() = runTest {
    dao.replaceLibraryContents(
      1,
      listOf(artist("ar-alpha", "Alpha Artist", 1), artist("ar-beta", "Beta Artist", 1)),
      listOf(album("al-alpha", "Alpha Album", 1), album("al-beta", "Beta Album", 1)),
      listOf(
        song("s-alpha", "Alpha Track", 1, albumId = "al-alpha"),
        song("s-beta", "Beta Track", 1, albumId = "al-beta"),
      ),
    )

    val alpha = repository.search(1, "Alpha", 10)
    assertThat(alpha.songs.map { it.id }).containsExactly("s-alpha")
    assertThat(alpha.albums.map { it.id }).containsExactly("al-alpha")
    assertThat(alpha.artists.map { it.id }).containsExactly("ar-alpha")

    val beta = repository.search(1, "Beta", 10)
    assertThat(beta.songs.map { it.id }).containsExactly("s-beta")
    assertThat(beta.albums.map { it.id }).containsExactly("al-beta")
    assertThat(beta.artists.map { it.id }).containsExactly("ar-beta")
  }

  @Test
  fun searchPassesTheLimitThroughToTheDao() = runTest {
    dao.replaceLibraryContents(
      1,
      listOf(artist("ar1", "Track Artist One", 1), artist("ar2", "Track Artist Two", 1)),
      listOf(album("al1", "Track Album One", 1), album("al2", "Track Album Two", 1)),
      listOf(song("s1", "Track One", 1, albumId = "al1"), song("s2", "Track Two", 1, albumId = "al2")),
    )

    val limited = repository.search(1, "Track", 1)
    assertThat(limited.songs).hasSize(1)
    assertThat(limited.albums).hasSize(1)
    assertThat(limited.artists).hasSize(1)

    val unlimited = repository.search(1, "Track", 10)
    assertThat(unlimited.songs).hasSize(2)
    assertThat(unlimited.albums).hasSize(2)
    assertThat(unlimited.artists).hasSize(2)
  }

  /**
   * A `%` or `_` somebody types is a character, not a wildcard. The decoy is chosen so that it
   * matches only if it were one: `LIKE '%A%Z%'` finds "AxyzZ Marker" as well.
   */
  @Test
  fun searchTakesPercentAndUnderscoreLiterally() = runTest {
    dao.replaceLibraryContents(
      1,
      listOf(artist("ar-real", "A%Z Marker", 1), artist("ar-decoy", "AxyzZ Marker", 1)),
      listOf(album("al-real", "A%Z Marker", 1), album("al-decoy", "AxyzZ Marker", 1)),
      listOf(
        song("s-real", "A%Z Marker", 1, albumId = "al-real"),
        song("s-decoy", "AxyzZ Marker", 1, albumId = "al-decoy"),
      ),
    )

    val result = repository.search(1, "A%Z", 10)

    assertThat(result.songs.map { it.id }).containsExactly("s-real")
    assertThat(result.albums.map { it.id }).containsExactly("al-real")
    assertThat(result.artists.map { it.id }).containsExactly("ar-real")
  }

  /** A trailing space is what a soft keyboard inserts after autocomplete. */
  @Test
  fun searchTrimsWhitespaceAroundTheQuery() = runTest {
    dao.replaceLibraryContents(1, emptyList(), emptyList(), listOf(song("s1", "Alpha Track", 1, albumId = "al1")))

    assertThat(repository.search(1, "  Alpha  ", 10).songs.map { it.id }).containsExactly("s1")
  }

  @Test
  fun searchOnABlankQueryReturnsEmptyWithoutMatchingEverything() = runTest {
    dao.replaceLibraryContents(
      1,
      listOf(artist("ar1", "Anything", 1)),
      listOf(album("al1", "Anything", 1)),
      listOf(song("s1", "Anything", 1, albumId = "al1")),
    )

    val result = repository.search(1, "   ", 10)

    assertThat(result.songs).isEmpty()
    assertThat(result.albums).isEmpty()
    assertThat(result.artists).isEmpty()
  }

  @Test
  fun searchFindsATitleWhateverItsCaseOrAccents() = runTest {
    // The reported defect. SQLite's own LIKE folds A-Z and nothing else.
    dao.replaceLibraryContents(
      1,
      listOf(artist("ar", "Björk", 1)),
      listOf(album("al", "Ágætis byrjun", 1)),
      listOf(song("s", "Über den Wolken", 1, albumId = "al")),
    )

    assertThat(repository.search(1, "über", 10).songs.map { it.id }).containsExactly("s")
    assertThat(repository.search(1, "uber", 10).songs.map { it.id }).containsExactly("s")
    assertThat(repository.search(1, "ÜBER", 10).songs.map { it.id }).containsExactly("s")
    assertThat(repository.search(1, "bjork", 10).artists.map { it.id }).containsExactly("ar")
    assertThat(repository.search(1, "agaetis", 10).albums.map { it.id }).containsExactly("al")
  }

  @Test
  fun searchFindsWordsInAnyOrderAcrossTitleArtistAndAlbum() = runTest {
    dao.replaceLibraryContents(
      1,
      emptyList(),
      listOf(album("al", "Kind of Blue", 1).by("Miles Davis")),
      listOf(
        song("so-what", "So What", 1, albumId = "al").by("Miles Davis", "Kind of Blue"),
        song("so-long", "So Long", 1, albumId = "al").by("Miles Davis", "Kind of Blue"),
        song("other-so-what", "So What", 1, albumId = "x").by("Pink", "Funhouse"),
      ),
    )

    assertThat(repository.search(1, "miles so what", 10).songs.map { it.id }).containsExactly("so-what")
    assertThat(repository.search(1, "what blue", 10).songs.map { it.id }).containsExactly("so-what")
    assertThat(repository.search(1, "davis blue", 10).albums.map { it.id }).containsExactly("al")
    // Every word has to be there: "miles" alone does not carry a row that has no "funhouse".
    assertThat(repository.search(1, "miles funhouse", 10).songs).isEmpty()
  }

  @Test
  fun searchPutsTheBestMatchFirstAndAppliesTheLimitAfterThat() = runTest {
    // Every one of these contains "blue"; alphabetical order is the reverse of a useful one.
    dao.replaceLibraryContents(
      1,
      emptyList(),
      emptyList(),
      listOf(
        song("only-the-album", "All Together", 1, albumId = "al").by("Miles Davis", "Kind of Blue"),
        song("inside-a-word", "Drblues", 1, albumId = "al").by("X", "Y"),
        song("a-later-word", "Kind of Blue", 1, albumId = "al").by("X", "Y"),
        song("starts-with-it", "Blue Train", 1, albumId = "al").by("X", "Y"),
        song("is-exactly-it", "Blue", 1, albumId = "al").by("X", "Y"),
      ),
    )

    assertThat(repository.search(1, "blue", 10).songs.map { it.id }).containsExactly(
      "is-exactly-it", "starts-with-it", "a-later-word", "inside-a-word", "only-the-album",
    )
    assertThat(repository.search(1, "blue", 2).songs.map { it.id })
      .containsExactly("is-exactly-it", "starts-with-it")
  }

  @Test
  fun aNamedOnlySearchLeavesOutARowThatOnlyMatchesByItsArtist() = runTest {
    dao.replaceLibraryContents(
      1,
      listOf(artist("ar", "Miles Davis", 1)),
      listOf(album("al", "Kind of Blue", 1).by("Miles Davis"), album("tribute", "For Miles", 1).by("X")),
      listOf(
        song("theirs", "So What", 1, albumId = "al").by("Miles Davis", "Kind of Blue"),
        song("named", "Miles Ahead", 1, albumId = "al").by("X", "Y"),
      ),
    )

    val named = repository.search(1, "miles", 10, namedOnly = true)

    assertThat(named.artists.map { it.id }).containsExactly("ar")
    assertThat(named.albums.map { it.id }).containsExactly("tribute")
    assertThat(named.songs.map { it.id }).containsExactly("named")
    // One word in the name is enough; the others may be the artist's.
    assertThat(repository.search(1, "davis what", 10, namedOnly = true).songs.map { it.id })
      .containsExactly("theirs")
  }

  // ---- coverArtUrl(coverArtId, sizePx) ---------------------------------------------------------

  @Test
  fun coverArtUrlPassesTheCoverArtIdThroughToTheSource() = runTest {
    signIn()

    assertThat(repository.coverArtUrl("art-one", null)).contains("id=art-one")
    assertThat(repository.coverArtUrl("art-two", null)).contains("id=art-two")
  }

  @Test
  fun coverArtUrlPassesTheSizeThroughToTheSource() = runTest {
    signIn()

    assertThat(repository.coverArtUrl("art-1", 128)).contains("size=128")
    assertThat(repository.coverArtUrl("art-1", 256)).contains("size=256")
    assertThat(repository.coverArtUrl("art-1", null)).doesNotContain("size=")
  }
}
