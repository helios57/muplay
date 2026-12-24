package io.github.helios57.nitrosonic.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.database.entity.KeptSongsUsage
import io.github.helios57.nitrosonic.database.entity.LibraryEntity
import io.github.helios57.nitrosonic.database.entity.SongEntity
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.Playlist
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The play counts over the real schema, beside the saved playlists that share the same audio. */
@RunWith(AndroidJUnit4::class)
class SongPlayRepositoryTest {

  private lateinit var db: NitrosonicDatabase
  private lateinit var plays: SongPlayRepository
  private lateinit var playlists: OfflineRepository

  private val clock = object : Clock() {
    var now = 1_000L
    override fun instant(): Instant = Instant.ofEpochMilli(now)
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = this
  }

  @Before
  fun setUp(): Unit = runBlocking {
    db = Room.inMemoryDatabaseBuilder(
      ApplicationProvider.getApplicationContext(),
      NitrosonicDatabase::class.java,
    ).build()
    plays = SongPlayRepository(db.songPlayDao(), db.browseDao(), clock)
    playlists = OfflineRepository(db.offlineDao(), clock)
    db.libraryDao().mergeFromServer(
      listOf(
        LibraryEntity(1, "Music", LibraryRole.UNASSIGNED),
        LibraryEntity(2, "Books", LibraryRole.UNASSIGNED),
      ),
    )
    db.libraryDao().setRole(2, LibraryRole.AUDIOBOOKS)
    listOf(1 to listOf("s1", "s2"), 2 to listOf("chapter")).forEach { (library, ids) ->
      db.browseDao().replaceLibraryContents(
        libraryId = library,
        artists = emptyList(),
        albums = emptyList(),
        songs = ids.map { songEntity(it, library) },
      )
    }
  }

  @After
  fun tearDown() {
    if (::db.isInitialized) db.close()
  }

  @Test
  fun everyPlayAddsOneAndMovesTheLastPlayedTime(): Unit = runBlocking {
    plays.recordPlay("s1")
    clock.now = 5_000L
    plays.recordPlay("s1")
    plays.recordPlay("s2")

    val rows = plays.all().associateBy { it.songId }
    assertThat(rows.getValue("s1").playCount).isEqualTo(2)
    assertThat(rows.getValue("s1").lastPlayedAtEpochMs).isEqualTo(5_000L)
    assertThat(rows.getValue("s1").durationSeconds).isEqualTo(200)
    assertThat(rows.getValue("s2").playCount).isEqualTo(1)
  }

  @Test
  fun aSongThatIsNotMusicOrIsGoneHasNoLength(): Unit = runBlocking {
    plays.recordPlay("chapter")
    plays.recordPlay("gone from the server")

    assertThat(plays.all().map { it.durationSeconds }).containsExactly(null, null)
  }

  @Test
  fun aKeptSongIsCountedOnceItIsWholeAndNotWhileAPlaylistHoldsItAnyway(): Unit = runBlocking {
    plays.recordPlay("s1")
    assertThat(plays.startKeeping("s1")).isTrue
    assertThat(plays.keptIds()).containsExactly("s1")
    assertThat(plays.usage().first()).isEqualTo(KeptSongsUsage(0, 0))

    assertThat(plays.finishKeeping("s1", 4_000L)).isTrue
    assertThat(plays.usage().first()).isEqualTo(KeptSongsUsage(1, 4_000L))
    assertThat(plays.all().single().inSavedPlaylist).isFalse

    playlists.save(playlist("p"), listOf(plays.song("s1")!!))
    assertThat(plays.usage().first()).isEqualTo(KeptSongsUsage(0, 0))
    assertThat(plays.all().single().inSavedPlaylist).isTrue
  }

  @Test
  fun aSongNoLongerKeptIsStillKnownBySize(): Unit = runBlocking {
    plays.recordPlay("s1")
    plays.startKeeping("s1")
    plays.finishKeeping("s1", 4_000L)

    plays.stopKeeping("s1")

    val row = plays.all().single()
    assertThat(row.kept).isFalse
    assertThat(row.sizeBytes).isEqualTo(4_000L)
    assertThat(row.playCount).isEqualTo(1)
    assertThat(plays.keptIds()).isEmpty()
  }

  /** The size is what says the audio is here, and the one it had belongs to a copy that is gone. */
  @Test
  fun aSongKeptForTheSecondTimeIsNotHereUntilItIsDownloadedAgain(): Unit = runBlocking {
    plays.recordPlay("s1")
    plays.startKeeping("s1")
    plays.finishKeeping("s1", 4_000L)
    plays.stopKeeping("s1")

    assertThat(plays.startKeeping("s1")).isTrue

    assertThat(plays.all().single().kept).isTrue
    assertThat(plays.all().single().sizeBytes).isNull()
    assertThat(plays.usage().first()).isEqualTo(KeptSongsUsage(0, 0))
  }

  @Test
  fun aSongClearedWhileItDownloadedIsNotKept(): Unit = runBlocking {
    plays.recordPlay("s1")
    plays.startKeeping("s1")

    plays.clear()

    assertThat(plays.finishKeeping("s1", 4_000L)).isFalse
    assertThat(plays.startKeeping("s1")).isFalse
    assertThat(plays.all()).isEmpty()
  }

  @Test
  fun aSongIsReadFromTheLibrary(): Unit = runBlocking {
    assertThat(plays.song("s2")?.title).isEqualTo("Title of s2")
    assertThat(plays.song("nobody")).isNull()
  }

  private fun playlist(id: String) =
    Playlist(id = id, name = id, songCount = 0, durationSeconds = 0, owner = null, coverArtId = null)

  private fun songEntity(id: String, library: Int) = SongEntity(
    id = id, libraryId = library, albumId = null, artistId = null, title = "Title of $id",
    albumName = null, artistName = null, trackNumber = 1, discNumber = 1,
    durationSeconds = 200, suffix = "mp3", coverArtId = null, sortTitle = id,
  )
}
