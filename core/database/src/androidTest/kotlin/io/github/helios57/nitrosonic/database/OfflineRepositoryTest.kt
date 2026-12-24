package io.github.helios57.nitrosonic.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.database.entity.AlbumEntity
import io.github.helios57.nitrosonic.database.entity.LibraryEntity
import io.github.helios57.nitrosonic.database.entity.SongEntity
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.Song
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The offline bookkeeping, over the real schema: which playlists are kept, in what order, which
 * songs still need their audio, and which audio nothing needs any more.
 */
@RunWith(AndroidJUnit4::class)
class OfflineRepositoryTest {

  private lateinit var db: NitrosonicDatabase
  private lateinit var repository: OfflineRepository

  private val clock = Clock.fixed(Instant.ofEpochMilli(1_000), ZoneOffset.UTC)

  @Before
  fun setUp(): Unit = runBlocking {
    db = Room.inMemoryDatabaseBuilder(
      ApplicationProvider.getApplicationContext(),
      NitrosonicDatabase::class.java,
    ).build()
    repository = OfflineRepository(db.offlineDao(), clock)
    db.libraryDao().mergeFromServer(listOf(LibraryEntity(1, "Music", LibraryRole.UNASSIGNED)))
    db.browseDao().replaceLibraryContents(
      libraryId = 1,
      artists = emptyList(),
      albums = listOf(
        AlbumEntity(
          id = "al", libraryId = 1, artistId = null, name = "Album", artistName = "Artist",
          coverArtId = null, songCount = 4, durationSeconds = 0, sortName = "album",
        ),
      ),
      songs = (1..4).map { n ->
        SongEntity(
          id = "s$n", libraryId = 1, albumId = "al", artistId = null, title = "Song $n",
          albumName = "Album", artistName = "Artist", trackNumber = n, discNumber = 1,
          durationSeconds = 10 * n, suffix = "mp3", coverArtId = null, sortTitle = "song $n",
        )
      },
    )
  }

  @After
  fun tearDown() = db.close()

  private fun playlist(id: String, name: String) =
    Playlist(id = id, name = name, songCount = 0, durationSeconds = 0, owner = "me", coverArtId = null)

  private fun songs(vararg ids: String): List<Song> = runBlocking {
    ids.map { id -> MirrorMapper.song(db.browseDao().songsByIds(listOf(id)).single()) }
  }

  @Test
  fun aSavedPlaylistKeepsItsOrderAndCountsWhatIsDownloaded(): Unit = runBlocking {
    repository.save(playlist("p", "Night"), songs("s3", "s1", "s2"))

    assertThat(repository.songs("p").map { it.id }).containsExactly("s3", "s1", "s2")
    assertThat(repository.pending().map { it.songId }).containsExactlyInAnyOrder("s1", "s2", "s3")

    repository.markDownloaded("s1")
    val saved = repository.observe().first().single()
    assertThat(saved.playlist.name).isEqualTo("Night")
    assertThat(saved.playlist.songCount).isEqualTo(3)
    assertThat(saved.playlist.durationSeconds).isEqualTo(60)
    assertThat(saved.total).isEqualTo(3)
    assertThat(saved.downloaded).isEqualTo(1)
    assertThat(saved.isComplete).isFalse
    assertThat(repository.pending().map { it.songId }).containsExactlyInAnyOrder("s2", "s3")
  }

  @Test
  fun aSongInTwoPlaylistsIsDownloadedOnceAndKeptUntilBothAreGone(): Unit = runBlocking {
    repository.save(playlist("a", "A"), songs("s1", "s2"))
    repository.save(playlist("b", "B"), songs("s2", "s3"))
    repository.markDownloaded("s2")

    assertThat(repository.observe().first().map { it.downloaded }).containsExactly(1, 1)
    // Removing A frees s1 only: s2 is still B's.
    assertThat(repository.remove("a")).containsExactly("s1")
    assertThat(repository.remove("b")).containsExactlyInAnyOrder("s2", "s3")
    assertThat(repository.observe().first()).isEmpty()
    assertThat(repository.markDownloaded("s3")).describedAs("nothing holds s3 any more").isFalse
  }

  @Test
  fun savingAgainReplacesTheOrderAndFreesSongsThePlaylistNoLongerHas(): Unit = runBlocking {
    repository.save(playlist("p", "P"), songs("s1", "s2"))
    repository.markDownloaded("s1")

    val freed = repository.save(playlist("p", "P"), songs("s2", "s4"))

    assertThat(freed).containsExactly("s1")
    assertThat(repository.songs("p").map { it.id }).containsExactly("s2", "s4")
    assertThat(repository.downloadedIds()).isEmpty()
  }

  /** What a refresh of the playlists leaves behind. */
  private fun theServerHas(id: String, name: String, vararg ids: String): Unit = runBlocking {
    val listed = Playlist(id, name, songCount = ids.size, durationSeconds = 7, owner = "you", coverArtId = "pl-2")
    db.playlistDao().storeSongs(PlaylistMapper.withSongsRead(listed, "now"), PlaylistMapper.songs(id, songs(*ids)))
  }

  @Test
  fun aKeptPlaylistFollowsWhatTheServerHasNow(): Unit = runBlocking {
    repository.save(playlist("p", "P"), songs("s1", "s2"))
    repository.markDownloaded("s1")
    repository.markDownloaded("s2")
    theServerHas("p", "Renamed", "s2", "s3")

    assertThat(repository.followServer()).describedAs("the songs to delete").containsExactly("s1")

    assertThat(repository.songs("p").map { it.id }).containsExactly("s2", "s3")
    assertThat(repository.downloadedIds()).containsExactly("s2")
    assertThat(repository.pending().map { it.songId }).containsExactly("s3")
    val kept = checkNotNull(repository.playlist("p"))
    assertThat(kept.name).isEqualTo("Renamed")
    assertThat(kept.songCount).isEqualTo(2)
    assertThat(kept.durationSeconds).isEqualTo(7)
    assertThat(kept.owner).isEqualTo("you")
    assertThat(kept.coverArtId).isEqualTo("pl-2")
  }

  @Test
  fun aKeptPlaylistFollowsANewOrderAndASongThatWasTakenOutAtTheEnd(): Unit = runBlocking {
    repository.save(playlist("p", "P"), songs("s1", "s2", "s3"))

    theServerHas("p", "P", "s2", "s1", "s3")
    assertThat(repository.followServer()).isEmpty()
    assertThat(repository.songs("p").map { it.id }).containsExactly("s2", "s1", "s3")

    theServerHas("p", "P", "s2", "s1")
    assertThat(repository.followServer()).containsExactly("s3")
    assertThat(repository.songs("p").map { it.id }).containsExactly("s2", "s1")
  }

  @Test
  fun aKeptPlaylistTheServerDeletedOrThatWasNotReadYetStaysAsItIs(): Unit = runBlocking {
    repository.save(playlist("gone", "Gone"), songs("s1"))
    repository.save(playlist("unread", "Unread"), songs("s2"))
    db.playlistDao().replaceListing(PlaylistMapper.listing(listOf(playlist("unread", "Unread"))))
    theServerHas("other", "Not kept", "s4")

    assertThat(repository.followServer()).isEmpty()

    assertThat(repository.songs("gone").map { it.id }).containsExactly("s1")
    assertThat(repository.songs("unread").map { it.id }).containsExactly("s2")
    assertThat(repository.heldIds()).containsExactlyInAnyOrder("s1", "s2")
  }

  /** A query takes 999 values on an older phone and 32766 on this one. */
  @Test
  fun aPlaylistWithMoreSongsThanAQueryTakesValuesCanBeForgotten(): Unit = runBlocking {
    val song = songs("s1").single()
    repository.save(playlist("p", "Everything"), List(MORE_THAN_A_QUERY_TAKES) { song.copy(id = "big-$it") })

    assertThat(repository.remove("p")).hasSize(MORE_THAN_A_QUERY_TAKES)
    assertThat(repository.heldIds()).isEmpty()
  }

  @Test
  fun aSongTheServerNoLongerHasIsNotCountedAgainstThePlaylist(): Unit = runBlocking {
    repository.save(playlist("p", "P"), songs("s1", "s2"))
    db.browseDao().replaceLibraryContents(
      libraryId = 1,
      artists = emptyList(),
      albums = emptyList(),
      songs = emptyList(),
    )

    val saved = repository.observe().first().single()
    assertThat(saved.total).isZero
    assertThat(repository.songs("p")).isEmpty()
  }

  /** Added to the server and to the playlist since the last library sync, or before the first one. */
  @Test
  fun aSongTheLibraryHasNotSeenYetIsCountedAndFetched(): Unit = runBlocking {
    val new = songs("s1").single().copy(id = "new", title = "Brand New", suffix = "opus")
    val kept = songs("s1") + new
    db.playlistDao().storeSongs(
      PlaylistMapper.withSongsRead(playlist("p", "P"), "now"),
      PlaylistMapper.songs("p", kept),
    )
    repository.save(playlist("p", "P"), kept)

    assertThat(repository.observe().first().single().total).isEqualTo(2)
    val pending = repository.pending().single { it.songId == "new" }
    assertThat(pending.title).isEqualTo("Brand New")
    assertThat(pending.suffix).isEqualTo("opus")

    repository.markDownloaded("s1")
    repository.markDownloaded("new")
    assertThat(repository.observe().first().single().isComplete).isTrue
  }

  @Test
  fun aSongThatCameInFromTheServerWasNotAskedForUntilThePlaylistIsSavedAgain(): Unit = runBlocking {
    repository.save(playlist("p", "P"), songs("s1"))
    theServerHas("p", "P", "s1", "s2")
    repository.followServer()
    assertThat(repository.pending().associate { it.songId to it.asked })
      .isEqualTo(mapOf("s1" to true, "s2" to false))

    repository.save(playlist("p", "P"), songs("s1", "s2"))

    assertThat(repository.pending()).allMatch { it.asked }
  }

  @Test
  fun clearingForgetsEverything(): Unit = runBlocking {
    repository.save(playlist("p", "P"), songs("s1"))

    repository.clear()

    assertThat(repository.observe().first()).isEmpty()
    assertThat(repository.pending()).isEmpty()
    assertThat(repository.playlist("p")).isNull()
  }

  private companion object {
    const val MORE_THAN_A_QUERY_TAKES = 33_000
  }
}
