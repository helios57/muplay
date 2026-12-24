package io.github.helios57.nitrosonic.database

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.room.withTransaction
import io.github.helios57.nitrosonic.database.entity.BookSettingsEntity
import io.github.helios57.nitrosonic.database.entity.BookmarkEntity
import io.github.helios57.nitrosonic.database.entity.MediaProgressEntity
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/** A listener's places in their books, and what belongs to them. */
data class Places(
  val progress: List<MediaProgressEntity>,
  val bookmarks: List<BookmarkEntity>,
  val bookSettings: List<BookSettingsEntity>,
)

/** Where [PlacesImport] gets them from. [MuPlayPlaces] is the one that ships. */
fun interface PlacesSource {
  /** Null when there is nobody to ask: the app is not installed, or is too old to answer. */
  suspend fun read(): Places?
}

/**
 * Takes over the audiobook places of MuPlay, the app this one replaces. **Once**, and never again:
 * the two are not kept in step, and a bookmark deleted here must not come back.
 *
 * It does not ask whether both apps are signed in to the same server. Places are keyed by the
 * server's own ids and are not tied to an account here either (see [AccountReset]); one that no book
 * on this server has is never looked at.
 */
@Singleton
class PlacesImport @Inject constructor(
  private val database: NitrosonicDatabase,
  private val source: PlacesSource,
  @ListeningPreferences private val dataStore: DataStore<Preferences>,
) {

  /**
   * Never throws for a failure: it runs at every start of the app, and an import that did not work
   * is tried again at the next one. True when this call imported.
   */
  suspend fun importOnce(): Boolean = try {
    val places = if (dataStore.data.first()[DONE] == true) null else source.read()
    if (places != null) {
      store(places)
      // After the rows. Stopped in between, the next start does it again, which changes nothing.
      dataStore.edit { it[DONE] = true }
    }
    places != null
  } catch (e: CancellationException) {
    throw e
  } catch (_: Exception) {
    false
  }

  private suspend fun store(places: Places) = database.withTransaction {
    val here = database.mediaProgressDao().findAll().associateBy { it.mediaId }
    // The one listened to last is the place. This app may have been in use for a while already.
    places.progress
      .filter { it.lastPlayedAtEpochMs > (here[it.mediaId]?.lastPlayedAtEpochMs ?: Long.MIN_VALUE) }
      .forEach { database.mediaProgressDao().upsert(it) }

    val known = database.bookmarkDao().findAll().map { it.copy(id = 0) }.toSet()
    // Without the id it had there, which may be another bookmark's here.
    places.bookmarks.map { it.copy(id = 0) }
      .filterNot { it in known }
      .forEach { database.bookmarkDao().insert(it) }

    places.bookSettings
      .filter { database.bookSettingsDao().find(it.bookId) == null }
      .forEach { database.bookSettingsDao().upsert(it) }
  }

  companion object {
    internal val DONE = booleanPreferencesKey("places_imported_from_muplay")
  }
}
