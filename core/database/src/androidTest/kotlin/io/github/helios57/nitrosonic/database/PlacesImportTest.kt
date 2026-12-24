package io.github.helios57.nitrosonic.database

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.database.entity.BookSettingsEntity
import io.github.helios57.nitrosonic.database.entity.BookmarkEntity
import io.github.helios57.nitrosonic.database.entity.MediaProgressEntity
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** What is taken over from the app before this one, what wins, and that it happens once. */
@RunWith(AndroidJUnit4::class)
class PlacesImportTest {

  private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
  private lateinit var db: NitrosonicDatabase
  private lateinit var file: File
  private lateinit var dataStore: DataStore<Preferences>

  private var asked = 0
  private var answer: () -> Places? = { PLACES }

  private val import by lazy {
    PlacesImport(db, { asked++; answer() }, dataStore)
  }

  @Before
  fun setUp() {
    db = Room.inMemoryDatabaseBuilder(context, NitrosonicDatabase::class.java).build()
    file = File(context.filesDir, "places-import-test-${System.nanoTime()}.preferences_pb")
    dataStore = PreferenceDataStoreFactory.create { file }
  }

  @After
  fun tearDown() {
    db.close()
    file.delete()
  }

  @Test
  fun everythingIsTakenOverOnANewInstall(): Unit = runBlocking {
    assertThat(import.importOnce()).isTrue()

    assertThat(db.mediaProgressDao().findAll()).containsExactlyInAnyOrderElementsOf(PLACES.progress)
    assertThat(db.bookmarkDao().findAll().map { it.copy(id = 0) })
      .containsExactlyInAnyOrderElementsOf(PLACES.bookmarks.map { it.copy(id = 0) })
    assertThat(db.bookSettingsDao().find("book")).isEqualTo(PLACES.bookSettings.single())
  }

  @Test
  fun itHappensOnceAndABookmarkDeletedHereStaysDeleted(): Unit = runBlocking {
    import.importOnce()
    db.bookmarkDao().findAll().forEach { db.bookmarkDao().delete(it.id) }

    assertThat(import.importOnce()).isFalse()

    assertThat(asked).isEqualTo(1)
    assertThat(db.bookmarkDao().findAll()).isEmpty()
  }

  @Test
  fun thePlaceListenedToLastWinsWhicheverAppItIsFrom(): Unit = runBlocking {
    db.mediaProgressDao().upsert(progress("old-here", positionMs = 1L, playedAt = 10L))
    db.mediaProgressDao().upsert(progress("new-here", positionMs = 2L, playedAt = 9_000L))
    db.bookSettingsDao().upsert(BookSettingsEntity("book", 2f, false))

    import.importOnce()

    assertThat(db.mediaProgressDao().find("old-here")?.positionMs).isEqualTo(700_000L)
    assertThat(db.mediaProgressDao().find("new-here")?.positionMs).isEqualTo(2L)
    // Chosen in this app, so it stays.
    assertThat(db.bookSettingsDao().find("book")?.speed).isEqualTo(2f)
  }

  @Test
  fun aBookmarkMadeHereIsNotReplacedByOneWithTheSameNumber(): Unit = runBlocking {
    val mine = BookmarkEntity(7, "book", "file", 5L, "made here", 1L)
    db.bookmarkDao().insert(mine)

    import.importOnce()

    assertThat(db.bookmarkDao().findAll()).hasSize(3).contains(mine)
  }

  /** What a start after one that was stopped between the rows and the mark does. */
  @Test
  fun importingTheSameTwiceLeavesNoSecondCopy(): Unit = runBlocking {
    import.importOnce()
    dataStore.updateData { androidx.datastore.preferences.core.emptyPreferences() }

    assertThat(import.importOnce()).isTrue()

    assertThat(db.bookmarkDao().findAll()).hasSize(2)
    assertThat(db.mediaProgressDao().findAll()).hasSize(2)
  }

  @Test
  fun withNobodyToAskOrAFailureItIsTriedAgain(): Unit = runBlocking {
    answer = { null }
    assertThat(import.importOnce()).isFalse()
    answer = { throw IOException("the other app was being updated") }
    assertThat(import.importOnce()).isFalse()
    answer = { PLACES }

    assertThat(import.importOnce()).isTrue()

    assertThat(db.mediaProgressDao().findAll()).hasSize(2)
  }

  /** The shipped source on a phone without MuPlay, which is every phone of a new listener. */
  @Test
  fun withoutTheOtherAppThereIsNothingToImport(): Unit = runBlocking {
    assertThat(MuPlayPlaces(context).read()).isNull()
  }

  private companion object {
    fun progress(id: String, positionMs: Long, playedAt: Long) =
      MediaProgressEntity(id, positionMs, false, playedAt, 1f, false, 0f)

    val PLACES = Places(
      progress = listOf(
        progress("old-here", positionMs = 700_000L, playedAt = 5_000L),
        progress("new-here", positionMs = 800_000L, playedAt = 5_000L),
      ),
      bookmarks = listOf(
        BookmarkEntity(7, "book", "file", 61_000L, "first", 100L),
        BookmarkEntity(8, "book", "file", 62_000L, "second", 200L),
      ),
      bookSettings = listOf(BookSettingsEntity("book", 1.35f, true)),
    )
  }
}
