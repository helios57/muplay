package io.github.helios57.nitrosonic.database

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.database.entity.LibraryEntity
import io.github.helios57.nitrosonic.database.entity.MediaProgressEntity
import io.github.helios57.nitrosonic.model.Album
import io.github.helios57.nitrosonic.model.AlbumWithSongs
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.MusicLibrary
import io.github.helios57.nitrosonic.model.ScanStatus
import io.github.helios57.nitrosonic.model.Song
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import io.github.helios57.nitrosonic.network.SubsonicSource
import io.github.helios57.nitrosonic.network.SubsonicSourceFactory
import java.io.File
import java.time.Clock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What signing out forgets, and what it promises to keep.
 *
 * The defect this exists for: sign-out cleared the credentials and nothing else, so the next
 * account inherited the previous one's library mirror -- including libraries it may not read,
 * which its first sync then asked for by id -- and the previous account's sync watermark, which can
 * make that first sync decide there is nothing to do.
 */
@RunWith(AndroidJUnit4::class)
class AccountResetTest {

  private lateinit var db: NitrosonicDatabase
  private lateinit var file: File
  private lateinit var dataStore: DataStore<Preferences>
  private lateinit var credentialStore: CredentialStore
  private val cleared = mutableListOf<String>()

  @Before
  fun setUp() = runTest {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    db = Room.inMemoryDatabaseBuilder(context, NitrosonicDatabase::class.java).build()
    file = File(context.filesDir, "account-reset-test-${System.nanoTime()}.preferences_pb")
    dataStore = PreferenceDataStoreFactory.create { file }
    credentialStore = CredentialStore(dataStore)
    credentialStore.save(SubsonicCredentials("http://localhost:4533", "admin", "testpass"))

    db.libraryDao().mergeFromServer(listOf(LibraryEntity(1, "Music", LibraryRole.MUSIC)))
    db.browseDao().replaceLibraryContents(
      libraryId = 1,
      artists = emptyList(),
      albums = listOf(MirrorMapper.albumEntity(Album("al-1", 1, "Album", null, null, null, 1, 60))),
      songs = listOf(
        MirrorMapper.songEntity(
          Song("s-1", 1, "Song", "al-1", "Album", null, null, 1, null, 60, "mp3", null),
        ),
      ),
    )
    db.syncWatermarkDao().store("scan-of-the-old-server")
    db.mediaProgressDao().upsert(MediaProgressEntity("book-1", 12_345L, false, 1L, 1f, false, 0f))
  }

  @After
  fun tearDown() = runTest {
    credentialStore.clear()
    file.delete()
    db.close()
  }

  private val source = FakeSubsonicSource()

  /** Done once the sync under test asks for an album, which is after it has read who is signed in. */
  private val reading = CompletableDeferred<Unit>()
  private val answered = CompletableDeferred<Unit>()

  private val syncEngine by lazy {
    val slow = object : SubsonicSource by source {
      override suspend fun getAlbum(albumId: String, musicFolderId: Int): AlbumWithSongs {
        reading.complete(Unit)
        answered.await()
        return source.getAlbum(albumId, musicFolderId)
      }
    }
    val provider = SubsonicSourceProvider(credentialStore, SubsonicSourceFactory { slow })
    SyncEngine(
      LibraryRepository(db.libraryDao(), provider), db.browseDao(), db.syncWatermarkDao(), provider,
      albumPageSize = 500, parallelism = 1, retryDelaysMs = emptyList(),
    )
  }

  private fun reset(vararg scoped: AccountScopedData) = AccountReset(
    credentialStore = credentialStore,
    database = db,
    syncEngine = syncEngine,
    scoped = scoped.toSet(),
  )

  /**
   * A first sync takes minutes and signing out takes a moment. The sync went on with the account it
   * had started with and put that account's library, and its watermark, back after they were cleared.
   */
  @Test
  fun signingOutDuringASyncLeavesNothingOfItBehind(): Unit = runBlocking {
    source.musicFolders = listOf(MusicLibrary(1, "Music", LibraryRole.UNASSIGNED))
    source.albumsByLibrary = mapOf(1 to listOf(Album("al-2", 1, "Late", null, null, null, 1, 60)))
    source.songsByAlbum = mapOf(
      "al-2" to listOf(Song("s-2", 1, "Late song", "al-2", "Late", null, null, 1, null, 60, "mp3", null)),
    )
    source.scanStatus = ScanStatus(isScanning = false, scannedCount = 1, lastScan = "a newer scan")
    val sync = async(Dispatchers.IO) { syncEngine.syncIfStale() }
    withTimeout(10_000) { reading.await() }

    // Bounded, because the server has not answered and signing out must not wait until it does.
    withTimeout(10_000) { reset().signOut() }
    answered.complete(Unit)

    val state = withTimeout(10_000) { sync.await() }
    assertThat((state as SyncState.Failed).cause).isInstanceOf(NotConfiguredException::class.java)
    assertThat(db.libraryDao().allIds()).isEmpty()
    assertThat(db.browseDao().songIdsInLibrary(1, listOf("s-1", "s-2"))).isEmpty()
    assertThat(db.syncWatermarkDao().read()).isNull()
  }

  @Test
  fun signingOutForgetsTheCredentials() = runTest {
    reset().signOut()

    assertThat(credentialStore.load()).isNull()
  }

  @Test
  fun signingOutForgetsTheLibraryMirrorAndTheWatermark() = runTest {
    reset().signOut()

    assertThat(db.libraryDao().allIds()).isEmpty()
    assertThat(db.browseDao().observeAlbums(1).first()).isEmpty()
    assertThat(db.browseDao().songIdsInLibrary(1, listOf("s-1"))).isEmpty()
    assertThat(db.syncWatermarkDao().read()).isNull()
  }

  @Test
  fun signingOutKeepsAudiobookPositionsBecauseTheConfirmationPromisesIt() = runTest {
    // ServerSection's confirmation says "Your audiobook positions stay on this phone."
    reset().signOut()

    assertThat(db.mediaProgressDao().find("book-1")?.positionMs).isEqualTo(12_345)
  }

  @Test
  fun signingOutKeepsBookmarksForTheSameReason() = runTest {
    val bookmarks = BookmarkRepository(db.bookmarkDao(), Clock.systemUTC())
    bookmarks.add("al-book", "book-1", 9_000L, "The letter")

    reset().signOut()

    assertThat(bookmarks.observe("al-book").first().map { it.note }).containsExactly("The letter")
  }

  @Test
  fun everyAccountScopedStoreIsClearedEvenIfOneOfThemFails() = runTest {
    val failing = AccountScopedData { cleared += "failing"; error("disk full") }
    val queue = AccountScopedData { cleared += "queue" }

    reset(failing, queue).signOut()

    assertThat(cleared).containsExactlyInAnyOrder("failing", "queue")
    assertThat(credentialStore.load()).isNull()
  }
}
