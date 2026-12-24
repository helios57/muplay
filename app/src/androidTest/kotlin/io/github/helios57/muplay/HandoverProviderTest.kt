package io.github.helios57.muplay

import android.content.ContentValues
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.os.ParcelFileDescriptor
import androidx.room.Room
import io.github.helios57.muplay.database.MuPlayDatabase
import io.github.helios57.muplay.database.entity.BookSettingsEntity
import io.github.helios57.muplay.database.entity.BookmarkEntity
import io.github.helios57.muplay.database.entity.MediaProgressEntity
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** What the app that replaces this one is given, over the real database file, and who is refused. */
@RunWith(AndroidJUnit4::class)
class HandoverProviderTest {

  private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

  /** A second Room over the shipped file, which is what the running app looks like to the provider. */
  private lateinit var database: MuPlayDatabase

  @Before
  fun setUp(): Unit = runBlocking {
    database = Room.databaseBuilder(context, MuPlayDatabase::class.java, MuPlayDatabase.DATABASE_NAME)
      .build()
    database.mediaProgressDao().upsert(PROGRESS)
    database.bookSettingsDao().upsert(BookSettingsEntity("handover-book", 1.35f, true))
    database.bookmarkDao().insert(BOOKMARK)
  }

  @After
  fun tearDown(): Unit = runBlocking {
    database.mediaProgressDao().clear(listOf(PROGRESS.mediaId))
    database.bookmarkDao().delete(BOOKMARK.id)
    database.openHelper.writableDatabase.execSQL("DELETE FROM book_settings WHERE bookId = 'handover-book'")
    database.close()
  }

  private fun rows(table: String): List<Map<String, String?>> =
    checkNotNull(
      context.contentResolver.query(
        Uri.parse("content://${HandoverProvider.AUTHORITY}/$table"), null, null, null, null,
      ),
    ).use { cursor ->
      buildList {
        while (cursor.moveToNext()) {
          add(cursor.columnNames.associateWith { cursor.getString(cursor.getColumnIndexOrThrow(it)) })
        }
      }
    }

  @Test
  fun aPlaceIsHandedOverWithEverythingThatBelongsToIt() {
    val row = rows("media_progress").single { it["mediaId"] == PROGRESS.mediaId }

    // Written by Room and not yet in the main file, so this also reads what is still in the log.
    assertThat(row["positionMs"]).isEqualTo("5025123")
    assertThat(row["isFinished"]).isEqualTo("0")
    assertThat(row["lastPlayedAtEpochMs"]).isEqualTo("1790000000123")
  }

  @Test
  fun aBookmarkIsHandedOverWithItsNoteAsItWasWritten() {
    val row = rows("bookmarks").single { it["mediaId"] == PROGRESS.mediaId }

    assertThat(row["note"]).isEqualTo(BOOKMARK.note)
    assertThat(row["positionMs"]).isEqualTo("61000")
    assertThat(row["createdAtEpochMs"]).isEqualTo("1780000000456")
  }

  @Test
  fun aBooksSpeedIsHandedOver() {
    val row = rows("book_settings").single { it["bookId"] == "handover-book" }

    assertThat(checkNotNull(row["speed"]).toFloat()).isEqualTo(1.35f)
    assertThat(row["skipSilence"]).isEqualTo("1")
  }

  @Test
  fun nothingElseIsOffered() {
    assertThatThrownBy { rows("songs") }.isInstanceOf(IllegalArgumentException::class.java)
    assertThatThrownBy {
      context.contentResolver.insert(
        Uri.parse("content://${HandoverProvider.AUTHORITY}/bookmarks"), ContentValues(),
      )
    }.isInstanceOf(UnsupportedOperationException::class.java)
  }

  /** The shell is a caller with another signature, and the only one a test has at hand. */
  @Test
  fun aCallerWithAnotherSignatureIsRefused() {
    val answer = InstrumentationRegistry.getInstrumentation().uiAutomation
      .executeShellCommandRwe("content query --uri content://${HandoverProvider.AUTHORITY}/bookmarks")
    answer[1].close()
    val out = ParcelFileDescriptor.AutoCloseInputStream(answer[0]).bufferedReader().readText()
    val err = ParcelFileDescriptor.AutoCloseInputStream(answer[2]).bufferedReader().readText()

    assertThat(out + err).contains("Only an app signed with MuPlay's key may read this.")
    assertThat(out + err).doesNotContain(BOOKMARK.note)
  }

  private companion object {
    val PROGRESS =
      MediaProgressEntity("handover-file", 5_025_123L, false, 1_790_000_000_123L, 1f, false, 0f)
    val BOOKMARK = BookmarkEntity(
      id = 990_001L,
      bookId = "handover-book",
      mediaId = PROGRESS.mediaId,
      positionMs = 61_000L,
      note = "Zürich, \"Kapitel 3\" – 100 %\nzweite Zeile",
      createdAtEpochMs = 1_780_000_000_456L,
    )
  }
}
