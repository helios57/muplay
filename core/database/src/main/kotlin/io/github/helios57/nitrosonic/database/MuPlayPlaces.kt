package io.github.helios57.nitrosonic.database

import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.helios57.nitrosonic.database.entity.BookSettingsEntity
import io.github.helios57.nitrosonic.database.entity.BookmarkEntity
import io.github.helios57.nitrosonic.database.entity.MediaProgressEntity
import javax.inject.Inject

/**
 * Reads the places out of MuPlay, 0.3.4 or later, on the same phone. Its `HandoverProvider` answers
 * only an app signed with the same key, and this end asks for the same: the name of a provider is
 * free for any app to take while MuPlay is not installed.
 */
class MuPlayPlaces @Inject constructor(
  @ApplicationContext private val context: Context,
) : PlacesSource {

  override suspend fun read(): Places? {
    val packages = context.packageManager
    val owner = packages.resolveContentProvider(AUTHORITY, 0)?.packageName ?: return null
    if (packages.checkSignatures(context.packageName, owner) != PackageManager.SIGNATURE_MATCH) {
      return null
    }
    return Places(
      progress = rows("media_progress") {
        MediaProgressEntity(
          mediaId = text("mediaId"),
          positionMs = text("positionMs").toLong(),
          isFinished = flag("isFinished"),
          lastPlayedAtEpochMs = text("lastPlayedAtEpochMs").toLong(),
          speed = text("speed").toFloat(),
          skipSilence = flag("skipSilence"),
          gainDb = text("gainDb").toFloat(),
        )
      },
      bookmarks = rows("bookmarks") {
        BookmarkEntity(
          bookId = text("bookId"),
          mediaId = text("mediaId"),
          positionMs = text("positionMs").toLong(),
          note = text("note"),
          createdAtEpochMs = text("createdAtEpochMs").toLong(),
        )
      },
      bookSettings = rows("book_settings") {
        BookSettingsEntity(
          bookId = text("bookId"),
          speed = text("speed").toFloat(),
          skipSilence = flag("skipSilence"),
        )
      },
    )
  }

  private fun <T> rows(table: String, row: Cursor.() -> T): List<T> =
    // No answer is a failure and not an empty table: taken for one, it would be the only import.
    checkNotNull(
      context.contentResolver.query(Uri.parse("content://$AUTHORITY/$table"), null, null, null, null),
    ) { "MuPlay did not answer for $table" }.use { cursor ->
      buildList { while (cursor.moveToNext()) add(cursor.row()) }
    }

  private fun Cursor.text(column: String): String = getString(getColumnIndexOrThrow(column))

  private fun Cursor.flag(column: String): Boolean = text(column) == "1"

  internal companion object {
    const val AUTHORITY = "io.github.helios57.muplay.handover"
  }
}
