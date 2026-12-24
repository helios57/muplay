package io.github.helios57.nitrosonic.database

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.database.entity.SongEntity
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.PlaylistWithSongs
import io.github.helios57.nitrosonic.model.ReplayGain
import io.github.helios57.nitrosonic.model.Song
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import io.github.helios57.nitrosonic.network.SubsonicErrorException
import io.github.helios57.nitrosonic.network.SubsonicSourceFactory
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The stored playlists, and what a refresh does to them.
 *
 * On the device tier because every promise here is about what is in the tables afterwards. Which
 * playlists count as out of date is `PlaylistMapperTest`'s, on the fast tier.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistRepositoryTest {

  private lateinit var db: NitrosonicDatabase
  private lateinit var file: File
  private lateinit var dataStore: DataStore<Preferences>
  private lateinit var credentialStore: CredentialStore
  private lateinit var source: FakeSubsonicSource
  private lateinit var repository: PlaylistRepository

  @Before
  fun setUp() = runTest {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    db = Room.inMemoryDatabaseBuilder(context, NitrosonicDatabase::class.java).build()
    source = FakeSubsonicSource()

    // Two libraries in the mirror, because a repository that answered "library 1" for everything
    // would pass every single-library test written against it.
    mirror(libraryId = 1, "music-1", "music-2")
    mirror(libraryId = 2, "book-1")

    file = File(context.filesDir, "playlist-repository-test-${System.nanoTime()}.preferences_pb")
    dataStore = PreferenceDataStoreFactory.create { file }
    credentialStore = CredentialStore(dataStore)
    credentialStore.save(SubsonicCredentials("http://localhost:4533", "alice", "sesame"))
    repository = newRepository()
  }

  /** What a restarted app has: the same database and nothing in memory. */
  private fun newRepository() = PlaylistRepository(
    dao = db.playlistDao(),
    sourceProvider = SubsonicSourceProvider(credentialStore, SubsonicSourceFactory { source }),
  )

  @After
  fun tearDown() = runTest {
    credentialStore.clear()
    file.delete()
    db.close()
  }

  // ---- What is stored ---------------------------------------------------------------------------

  @Test
  fun aRefreshedListAndItsSongsAreThereAfterARestartWithNoServer() = runTest {
    // The reported defect: every visit used to wait for the server, list and songs alike.
    server("zebra" to listOf("music-2", "music-1", "music-2"), "apple" to listOf("book-1"))
    assertThat(repository.refresh()).isEqualTo(2)

    source.failWith = IOException("no connection")
    val restarted = newRepository()

    // The server's order, not the alphabet's -- and a song that is in a playlist twice stays twice.
    assertThat(restarted.observe().first().playlists.map { it.id }).containsExactly("zebra", "apple")
    assertThat(songIds(restarted, "zebra")).containsExactly("music-2", "music-1", "music-2")
  }

  @Test
  fun aSongTheMirrorHasNeverSeenIsStillThereAndInTheLibraryBeingBrowsed() = runTest {
    val fresh = stub("brand-new").copy(
      title = "Brand New", artistName = "Somebody", albumName = "Just Out", durationSeconds = 211,
      coverArtId = "cover", replayGain = ReplayGain(-6.5f, null, 0.9f),
    )
    source.playlists["p"] = PlaylistWithSongs(playlist("p"), listOf(fresh, stub("book-1")))
    repository.refresh()

    val songs = repository.observe("p", fallbackLibraryId = 1).first()!!.songs

    assertThat(songs[0]).isEqualTo(fresh.copy(libraryId = 1))
    // The mirror's own library wins for the one it knows, whatever is being browsed: that is what
    // decides which player a chapter opens in.
    assertThat(songs[1].libraryId).isEqualTo(2)
  }

  @Test
  fun aPlaylistWhoseSongsHaveNotBeenReadIsNotReportedAsEmpty() = runTest {
    server("listed" to listOf("music-1"))
    source.beforeCall = { if (it.startsWith("getPlaylist(")) throw IOException("dropped") }
    repository.refresh()

    assertThat(repository.observe().first().playlists.map { it.id }).containsExactly("listed")
    assertThat(repository.observe("listed", 1).first()).isNull()
  }

  // ---- What a refresh asks for ------------------------------------------------------------------

  @Test
  fun aSecondRefreshReadsOnlyThePlaylistsTheServerHasStampedAnew() = runTest {
    server("same" to listOf("music-1"), "edited" to listOf("music-1"))
    repository.refresh()
    source.callLog.clear()

    // What an edit looks like on the wire: same name and same count, and a new `changed`.
    source.playlists["edited"] =
      PlaylistWithSongs(playlist("edited", changed = "2026-09-08T21:00:00Z"), listOf(stub("music-2")))
    newRepository().refresh()

    assertThat(source.callLog).containsExactly("getPlaylists()", "getPlaylist(edited)")
    assertThat(songIds(repository, "edited")).containsExactly("music-2")
    assertThat(songIds(repository, "same")).containsExactly("music-1")
  }

  @Test
  fun aPlaylistDeletedOnTheServerIsForgottenWithItsSongs() = runTest {
    server("stays" to listOf("music-1"), "goes" to listOf("music-2"))
    repository.refresh()

    source.playlists.remove("goes")
    repository.refresh()

    assertThat(repository.observe().first().playlists.map { it.id }).containsExactly("stays")
    assertThat(repository.observe("goes", 1).first()).isNull()
    assertThat(repository.observe().first().libraries).containsOnlyKeys("stays")
  }

  @Test
  fun onePlaylistTheServerWillNotGiveCostsTheOthersNothingAndIsAskedForAgain() = runTest {
    server("a" to listOf("music-1"), "b" to listOf("music-2"), "c" to listOf("book-1"))
    source.beforeCall = { if (it == "getPlaylist(b)") throw IOException("dropped") }
    repository.refresh()
    assertThat(songIds(repository, "a")).containsExactly("music-1")
    assertThat(songIds(repository, "c")).containsExactly("book-1")

    source.beforeCall = null
    source.callLog.clear()
    repository.refresh()

    assertThat(source.callLog).containsExactly("getPlaylists()", "getPlaylist(b)")
    assertThat(songIds(repository, "b")).containsExactly("music-2")
  }

  @Test
  fun aRefreshThatCannotReachTheServerThrowsAndLeavesTheStoredCopyAlone() = runTest {
    server("p" to listOf("music-1"))
    repository.refresh()
    source.failWith = IOException("no connection")

    val failure = runCatching { repository.refresh() }.exceptionOrNull()

    assertThat(failure).isInstanceOf(IOException::class.java)
    assertThat(songIds(repository, "p")).containsExactly("music-1")
  }

  @Test
  fun refreshingOnePlaylistReadsItWhateverItsStampSaysAndKeepsItsPlace() = runTest {
    // Whatever its stamp says, because a server-side smart playlist changes without being edited.
    server("first" to listOf("music-1"), "second" to listOf("music-1"))
    repository.refresh()
    source.playlists["first"] =
      PlaylistWithSongs(playlist("first", songCount = 2), listOf(stub("music-1"), stub("music-2")))
    source.callLog.clear()

    repository.refresh("first")

    assertThat(source.callLog).containsExactly("getPlaylist(first)")
    assertThat(songIds(repository, "first")).containsExactly("music-1", "music-2")
    assertThat(repository.observe().first().playlists.map { it.id to it.songCount })
      .containsExactly("first" to 2, "second" to 1)
  }

  @Test
  fun aPlaylistTheServerSaysIsGoneIsForgottenWhenItIsOpened() = runTest {
    server("gone" to listOf("music-1"))
    repository.refresh()
    source.failWith = SubsonicErrorException(70, "Playlist not found")

    assertThat(runCatching { repository.refresh("gone") }.isFailure).isTrue

    assertThat(repository.observe().first().playlists).isEmpty()
    assertThat(repository.observe("gone", 1).first()).isNull()
  }

  // ---- Editing ----------------------------------------------------------------------------------

  @Test
  fun aNewPlaylistIsOnTheScreenWithItsSongsAtOnce() = runTest {
    server("old" to listOf("music-1"))
    repository.refresh()

    val made = repository.create("For the car", listOf("music-2", "music-1"))

    assertThat(source.callLog).contains("createPlaylist(For the car, [music-2, music-1])")
    assertThat(repository.observe().first().playlists.map { it.name }).containsExactly("old", "For the car")
    assertThat(songIds(repository, made.id)).containsExactly("music-2", "music-1")
  }

  @Test
  fun moreSongsThanOneAddressHoldsGoInPartsAndInOrder() = runTest {
    val many = (1..250).map { "song-$it" }

    val made = repository.create("Everything", many)
    val added = repository.add(made.id, (241..360).map { "song-$it" })

    assertThat(songIds(repository, made.id)).isEqualTo((1..360).map { "song-$it" })
    assertThat(added).isEqualTo(110)
    val longest = source.callLog.maxOf { call -> Regex("song-\\d+").findAll(call).count() }
    assertThat(longest).isEqualTo(100)
  }

  @Test
  fun aSongThatIsInThePlaylistAlreadyIsNotAddedASecondTime() = runTest {
    server("p" to listOf("music-1"))
    repository.refresh()

    assertThat(repository.add("p", listOf("music-1", "music-2", "music-2"))).isEqualTo(1)
    assertThat(songIds(repository, "p")).containsExactly("music-1", "music-2")

    source.callLog.clear()
    assertThat(repository.add("p", listOf("music-2"))).isEqualTo(0)
    assertThat(source.callLog.filter { it.startsWith("updatePlaylist") }).isEmpty()
  }

  @Test
  fun theCopyOfASongThatWasTappedIsTheOneThatGoes() = runTest {
    server("p" to listOf("music-1", "music-2", "music-1"))
    repository.refresh()

    repository.removeSong("p", position = 2, songId = "music-1")

    assertThat(songIds(repository, "p")).containsExactly("music-1", "music-2")
  }

  @Test
  fun aSongAnotherClientHasMovedIsFoundAndNoOtherIsRemovedInItsPlace() = runTest {
    server("p" to listOf("music-1", "music-2", "book-1"))
    repository.refresh()
    source.playlists["p"] = PlaylistWithSongs(playlist("p"), listOf("book-1", "music-1", "music-2").map(::stub))

    repository.removeSong("p", position = 0, songId = "music-1")
    assertThat(songIds(repository, "p")).containsExactly("book-1", "music-2")

    // Gone on the server meanwhile: nothing left to take out, and nothing else is.
    repository.removeSong("p", position = 0, songId = "music-1")
    assertThat(songIds(repository, "p")).containsExactly("book-1", "music-2")
  }

  @Test
  fun aRenamedPlaylistHasItsNewNameAndItsSongs() = runTest {
    server("p" to listOf("music-1"))
    repository.refresh()

    repository.rename("p", "Mornings")

    assertThat(repository.observe().first().playlists.map { it.name }).containsExactly("Mornings")
    assertThat(songIds(repository, "p")).containsExactly("music-1")
  }

  @Test
  fun aDeletedPlaylistIsGoneOnBothSidesAndDeletingItTwiceIsNoFailure() = runTest {
    server("p" to listOf("music-1"), "stays" to listOf("music-2"))
    repository.refresh()

    repository.delete("p")
    repository.delete("p")

    assertThat(source.playlists.keys).containsExactly("stays")
    assertThat(repository.observe().first().playlists.map { it.id }).containsExactly("stays")
    assertThat(repository.observe("p", 1).first()).isNull()
  }

  @Test
  fun anEditTheServerRefusesThrowsAndChangesNothingHere() = runTest {
    server("p" to listOf("music-1"))
    repository.refresh()
    source.failWith = SubsonicErrorException(50, "User is not authorized")

    val edits = listOf<suspend () -> Unit>(
      { repository.create("New", listOf("music-1")) },
      { repository.add("p", listOf("music-2")) },
      { repository.removeSong("p", 0, "music-1") },
      { repository.rename("p", "Other") },
      { repository.delete("p") },
    )
    edits.forEach { edit -> assertThat(runCatching { edit() }.isFailure).isTrue }

    assertThat(repository.observe().first().playlists.map { it.name }).containsExactly("p")
    assertThat(songIds(repository, "p")).containsExactly("music-1")
  }

  @Test
  fun anEditThatWasSavedIsNoFailureWhenItCannotBeReadBack() = runTest {
    server("p" to listOf("music-1"))
    repository.refresh()
    source.beforeCall = { if (it.startsWith("getPlaylist(")) throw IOException("dropped") }

    repository.rename("p", "Mornings")

    assertThat(source.playlists.getValue("p").playlist.name).isEqualTo("Mornings")
  }

  @Test
  fun aPlaylistTheServerWillNotLetAnybodyChangeIsStoredAsThat() = runTest {
    source.playlists["smart"] = PlaylistWithSongs(playlist("smart").copy(readOnly = true), emptyList())
    source.playlists["mine"] = PlaylistWithSongs(playlist("mine"), emptyList())
    repository.refresh()

    assertThat(repository.observe().first().playlists.filter { it.readOnly }.map { it.id })
      .containsExactly("smart")
  }

  // ---- Signing out ------------------------------------------------------------------------------

  @Test
  fun anAnswerThatArrivesAfterASignOutIsNotStored() = runTest {
    server("theirs" to listOf("music-1"))
    val listing = CompletableDeferred<Unit>()
    source.gate = { call -> if (call == "getPlaylists()") listing.await() }
    val refresh = async { repository.refresh() }
    while (source.callLog.isEmpty()) yield()

    repository.clear()
    listing.complete(Unit)
    refresh.await()

    assertThat(repository.observe().first().playlists).isEmpty()
    assertThat(db.playlistDao().all()).isEmpty()
  }

  // ---- Which library a playlist is in -----------------------------------------------------------

  @Test
  fun aPlaylistIsPlacedInEveryLibraryItHasASongIn() = runTest {
    server(
      "music-only" to listOf("music-1", "music-2"),
      "book-only" to listOf("book-1"),
      // Rules out "take the first song's library", which `getPlaylist`'s own parameter invites.
      "mixed" to listOf("music-1", "book-1"),
    )
    repository.refresh()

    assertThat(repository.observe().first().libraries).isEqualTo(
      mapOf("music-only" to setOf(1), "book-only" to setOf(2), "mixed" to setOf(1, 2)),
    )
  }

  @Test
  fun aPlaylistOfUnknownSongsIsPlacedNowhereUntilASyncBringsThemWithNoRequest() = runTest {
    // Not "library 1". Absent is what the screen reads as "unknown", and it shows an unknown
    // playlist under every library rather than hiding one the server says exists.
    server("later" to listOf("arrives-later"), "empty" to emptyList())
    repository.refresh()
    assertThat(repository.observe().first().libraries).isEmpty()
    source.callLog.clear()

    mirror(libraryId = 2, "book-1", "arrives-later")

    assertThat(repository.observe().first().libraries).isEqualTo(mapOf("later" to setOf(2)))
    assertThat(source.callLog).isEmpty()
  }

  // -----------------------------------------------------------------------------------------------

  private suspend fun songIds(repository: PlaylistRepository, playlistId: String): List<String>? =
    repository.observe(playlistId, fallbackLibraryId = 1).first()?.songs?.map { it.id }

  private suspend fun mirror(libraryId: Int, vararg songIds: String) {
    db.browseDao().replaceLibraryContents(
      libraryId = libraryId,
      artists = emptyList(),
      albums = emptyList(),
      songs = songIds.map { songEntity(it, libraryId) },
    )
  }

  private fun server(vararg entries: Pair<String, List<String>>) {
    source.playlists = linkedMapOf()
    entries.forEach { (id, songIds) ->
      source.playlists[id] = PlaylistWithSongs(
        playlist = playlist(id, songCount = songIds.size),
        songs = songIds.map(::stub),
      )
    }
  }

  private fun playlist(id: String, songCount: Int = 1, changed: String? = "2026-09-08T20:00:00Z") =
    Playlist(
      id = id,
      name = id,
      songCount = songCount,
      durationSeconds = songCount * 5,
      owner = "alice",
      coverArtId = null,
      changed = changed,
    )

  private fun stub(id: String) = Song(
    id = id,
    libraryId = 0,
    title = id,
    albumId = null,
    albumName = null,
    artistId = null,
    artistName = null,
    trackNumber = null,
    discNumber = null,
    durationSeconds = 5,
    suffix = "mp3",
    coverArtId = null,
  )

  private fun songEntity(id: String, libraryId: Int) = SongEntity(
    id = id,
    libraryId = libraryId,
    albumId = null,
    artistId = null,
    title = id,
    albumName = null,
    artistName = null,
    trackNumber = null,
    discNumber = null,
    durationSeconds = 5,
    suffix = "mp3",
    coverArtId = null,
    sortTitle = id,
  )
}
