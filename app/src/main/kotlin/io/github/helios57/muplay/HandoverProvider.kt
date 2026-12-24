package io.github.helios57.muplay

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Binder
import android.os.Process
import io.github.helios57.muplay.database.MuPlayDatabase

/**
 * Hands a listener's audiobook places to Nitrosonic, the app that replaces this one. To Android the
 * two are different apps, and these three tables exist nowhere but on this phone.
 *
 * **Only an app signed with this app's own key gets an answer.** That is checked here for every
 * call, and not with a `signature` permission in the manifest: a permission is granted when the app
 * that asks for it is installed, and Nitrosonic may well be on the phone before the version of this
 * app that would declare it.
 *
 * It reads the file and not Room, so that it needs nothing of the app to have started and does not
 * migrate anything. A table that an old file does not have yet is an empty one.
 */
class HandoverProvider : ContentProvider() {

  override fun onCreate(): Boolean = true

  override fun query(
    uri: Uri,
    projection: Array<out String>?,
    selection: String?,
    selectionArgs: Array<out String>?,
    sortOrder: String?,
  ): Cursor {
    val context = requireNotNull(context)
    if (!isSignedLikeThisApp(context, Binder.getCallingUid())) {
      throw SecurityException("Only an app signed with MuPlay's key may read this.")
    }
    val table = uri.pathSegments.singleOrNull()
    val columns = TABLES[table] ?: throw IllegalArgumentException("Nothing is offered at $uri")
    val answer = MatrixCursor(columns)
    val file = context.getDatabasePath(MuPlayDatabase.DATABASE_NAME)
    // Nobody has used this app yet, and opening the file would make one.
    if (!file.exists()) return answer
    SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { database ->
      if (!database.has(checkNotNull(table))) return answer
      database.query(table, columns, null, null, null, null, null).use { rows ->
        while (rows.moveToNext()) {
          // SQLite converts a number to text and back without loss for what is stored here.
          answer.addRow(Array<Any?>(columns.size) { rows.getString(it) })
        }
      }
    }
    return answer
  }

  private fun isSignedLikeThisApp(context: Context, uid: Int): Boolean =
    context.packageManager.checkSignatures(uid, Process.myUid()) == PackageManager.SIGNATURE_MATCH

  private fun SQLiteDatabase.has(table: String): Boolean =
    rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(table))
      .use { it.moveToFirst() }

  override fun getType(uri: Uri): String? = null

  override fun insert(uri: Uri, values: ContentValues?): Uri = refuse()

  override fun update(
    uri: Uri,
    values: ContentValues?,
    selection: String?,
    selectionArgs: Array<out String>?,
  ): Int = refuse()

  override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
    refuse()

  private fun refuse(): Nothing = throw UnsupportedOperationException("This can only be read.")

  companion object {
    /** Nitrosonic's `MuPlayPlaces` names the same authority, tables and columns. */
    const val AUTHORITY = "io.github.helios57.muplay.handover"

    val TABLES: Map<String, Array<String>> = mapOf(
      "media_progress" to arrayOf(
        "mediaId", "positionMs", "isFinished", "lastPlayedAtEpochMs", "speed", "skipSilence", "gainDb",
      ),
      "bookmarks" to arrayOf("bookId", "mediaId", "positionMs", "note", "createdAtEpochMs"),
      "book_settings" to arrayOf("bookId", "speed", "skipSilence"),
    )
  }
}
