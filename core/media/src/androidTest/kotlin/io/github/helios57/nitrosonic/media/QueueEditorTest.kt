package io.github.helios57.nitrosonic.media

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaSessionService
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.helios57.nitrosonic.database.AudiobookRepository
import io.github.helios57.nitrosonic.database.LibraryRepository
import io.github.helios57.nitrosonic.database.NitrosonicDatabase
import io.github.helios57.nitrosonic.database.entity.LibraryEntity
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.Song
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import io.github.helios57.nitrosonic.network.SubsonicClient
import java.io.File
import java.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [QueueEditor] against a real session: the player it edits is asked what it has, not the editor.
 *
 * Nothing here plays and no server is asked for anything. What the edits sound like is
 * `:app`'s `QueueJourneyTest`.
 */
@RunWith(AndroidJUnit4::class)
class QueueEditorTest {

  private val context: Context = object : ContextWrapper(ApplicationProvider.getApplicationContext()) {
    override fun bindService(service: Intent, connection: ServiceConnection, flags: Int): Boolean =
      super.bindService(
        Intent(MediaSessionService.SERVICE_INTERFACE).setClassName(this, QueueOnlyService::class.java.name),
        connection,
        flags,
      )
  }

  private val listening = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val edits = java.util.Collections.synchronizedList(mutableListOf<QueueEdit>())
  private lateinit var db: NitrosonicDatabase
  private lateinit var credentials: File
  private lateinit var connection: PlaybackConnection
  private lateinit var repository: QueueRepository
  private lateinit var editor: QueueEditor

  @Before
  fun setUp(): Unit = runBlocking {
    db = Room.inMemoryDatabaseBuilder(context, NitrosonicDatabase::class.java).build()
    db.libraryDao().mergeFromServer(
      listOf(MUSIC, BOOKS).map { LibraryEntity(musicFolderId = it, name = "$it", role = LibraryRole.UNASSIGNED) },
    )
    db.libraryDao().setRole(MUSIC, LibraryRole.MUSIC)
    db.libraryDao().setRole(BOOKS, LibraryRole.AUDIOBOOKS)
    val nobody = SubsonicClient(SubsonicCredentials("http://localhost:1", "nobody", "nothing"))
    val (provider, file) = fixedSubsonicSourceProvider(context, nobody)
    credentials = file
    connection = PlaybackConnection(context, ArtworkUrls(provider))
    val snapshot = AudiobookSnapshot(
      AudiobookRepository(db.audiobookDao(), db.mediaProgressDao(), db.bookSettingsDao(), Clock.systemUTC()),
      db.mediaProgressDao(),
      db.bookSettingsDao(),
    )
    repository = QueueRepository(
      provider, LibraryRepository(db.libraryDao(), provider), snapshot, TranscodeSeekSupport.None,
    )
    editor = QueueEditor(connection, repository)
    val subscribed = kotlinx.coroutines.CompletableDeferred<Unit>()
    listening.launch { editor.edits.onSubscription { subscribed.complete(Unit) }.collect(edits::add) }
    subscribed.await()
  }

  @After
  fun tearDown() {
    listening.cancel()
    if (::connection.isInitialized) onMain { connection.release() }
    if (::db.isInitialized) db.close()
    if (::credentials.isInitialized) credentials.delete()
  }

  @Test
  fun aRemovedRowIsNamedAndComesBackToItsPlace(): Unit = runBlocking {
    queue("a", "b", "c", "d", at = 0)

    editor.remove(2)
    assertQueue("a", "b", "d", current = "a")
    val removed = lastEdit() as QueueEdit.Removed
    assertThat(removed.title).isEqualTo("Title c")

    editor.undo(removed.undo)
    assertQueue("a", "b", "c", "d", current = "a")
    // With a URL again: the controller's own copy of the item has none, and would never play.
    assertThat(onPlayer { it.getMediaItemAt(2).localConfiguration?.uri?.toString() }).contains("id=c")

    editor.undo(removed.undo)
    assertQueue("a", "b", "c", "d", current = "a")
  }

  @Test
  fun aRowThatIsNotThereIsNotRemoved(): Unit = runBlocking {
    queue("a", "b", at = 0)

    editor.remove(2)

    assertQueue("a", "b", current = "a")
    assertThat(edits).isEmpty()
  }

  @Test
  fun clearingKeepsThePlayingTrackAndUndoPutsTheRestBackAroundIt(): Unit = runBlocking {
    queue("a", "b", "c", "d", "e", at = 2)
    val transitions = countTransitions()

    editor.clear()
    assertQueue("c", current = "c")
    val cleared = lastEdit() as QueueEdit.Cleared
    assertThat(cleared.trackCount).isEqualTo(4)

    editor.undo(cleared.undo)
    assertQueue("a", "b", "c", "d", "e", current = "c")
    assertThat(transitions()).describedAs("changes of the playing item").isZero
  }

  @Test
  fun clearingAQueueOfOneSaysAndDoesNothing(): Unit = runBlocking {
    queue("a", at = 0)

    editor.clear()

    assertQueue("a", current = "a")
    assertThat(edits).isEmpty()
  }

  @Test
  fun theLastRowOfAllComesBackIntoTheEmptyQueue(): Unit = runBlocking {
    queue("a", at = 0)

    editor.remove(0)
    assertThat(onPlayer { it.mediaItemCount }).isZero
    editor.undo((lastEdit() as QueueEdit.Removed).undo)

    assertQueue("a", current = "a")
    assertThat(onPlayer { it.playWhenReady }).describedAs("an undo does not press Play").isFalse
  }

  @Test
  fun anUndoDoesNotReachIntoTheNextAlbum(): Unit = runBlocking {
    queue("a", "b", at = 0)
    editor.remove(1)
    val removed = lastEdit() as QueueEdit.Removed

    queue("x", "y", at = 1)
    editor.undo(removed.undo)

    assertQueue("x", "y", current = "y")
  }

  @Test
  fun shufflingReordersOnlyWhatComesAfterThePlayingTrack(): Unit = runBlocking {
    queue("a", "b", "c", "d", "e", "f", at = 1)
    val transitions = countTransitions()

    editor.shuffleNext()

    val order = order()
    assertThat(order.take(2)).containsExactly("a", "b")
    assertThat(order.drop(2)).containsExactlyInAnyOrder("c", "d", "e", "f").isNotEqualTo(listOf("c", "d", "e", "f"))
    assertThat(onPlayer { it.currentMediaItem?.mediaId }).isEqualTo("b")
    assertThat(onPlayer { it.shuffleModeEnabled }).describedAs("the player's own shuffle").isFalse
    assertThat(onPlayer { it.getMediaItemAt(2).localConfiguration?.uri?.toString() }).contains("id=${order[2]}")
    assertThat(transitions()).describedAs("changes of the playing item").isZero
  }

  @Test
  fun thePartsOfABookStayInOrder(): Unit = runBlocking {
    queue("a", "b", "c", "d", at = 0, libraryId = BOOKS)

    repeat(3) { editor.shuffleNext() }

    assertQueue("a", "b", "c", "d", current = "a")
  }

  /** The screens' own copy says what a row needs to say. */
  @Test
  fun theQueueOnTheScreenKnowsLengthsAndBooks(): Unit = runBlocking {
    queue("a", "b", at = 0, libraryId = BOOKS)
    connection.controller()
    assertThat(connection.queue.value.items.map { it.durationMs }).containsExactly(5_000L, 5_000L)
    assertThat(connection.queue.value.items.map { it.isBook }).containsExactly(true, true)
    assertThat(connection.state.value.libraryId).isEqualTo(BOOKS)
    assertThat(connection.state.value.artistId).isEqualTo("artist of a")
    assertThat(connection.state.value.albumId).isEqualTo("album of a")
  }

  // ---- the session -----------------------------------------------------------------------------

  private suspend fun queue(vararg ids: String, at: Int, libraryId: Int = MUSIC) {
    val items: List<MediaItem> = repository.mediaItems(PlaybackQueue.of(ids.map { song(it, libraryId) }))
    withTimeout(TIMEOUT_MS) { connection.onController { it.setMediaItems(items, at, 0L) } }
    awaitOrder(ids.toList())
  }

  private fun song(id: String, libraryId: Int) = Song(
    id = id,
    libraryId = libraryId,
    title = "Title $id",
    albumId = "album of $id",
    albumName = "Album",
    artistId = "artist of $id",
    artistName = "Artist",
    trackNumber = 1,
    discNumber = null,
    durationSeconds = 5,
    suffix = "mp3",
    coverArtId = null,
  )

  private fun order(): List<String> = onPlayer { player -> List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId } }

  /** The session resolves items it is given in a step of its own, so an edit lands a moment later. */
  private fun awaitOrder(expected: List<String>) {
    val deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000
    while (order() != expected && System.nanoTime() < deadline) Thread.sleep(20)
    assertThat(order()).isEqualTo(expected)
  }

  private fun assertQueue(vararg expected: String, current: String) {
    awaitOrder(expected.toList())
    assertThat(onPlayer { it.currentMediaItem?.mediaId }).isEqualTo(current)
  }

  private suspend fun lastEdit(): QueueEdit = withTimeout(TIMEOUT_MS) {
    while (edits.isEmpty()) kotlinx.coroutines.delay(20)
    edits.last()
  }

  private fun countTransitions(): () -> Int {
    var seen = 0
    onPlayer {
      it.addListener(
        object : Player.Listener {
          override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            seen++
          }
        },
      )
    }
    return { onPlayer { seen } }
  }

  private fun <T> onPlayer(read: (Player) -> T): T {
    var answer: Result<T>? = null
    onMain { answer = runCatching { read(checkNotNull(QueueOnlyService.running).player) } }
    return answer!!.getOrThrow()
  }

  private fun onMain(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

  private companion object {
    const val MUSIC = 1
    const val BOOKS = 2
    const val TIMEOUT_MS = 15_000L
  }
}
