package io.github.helios57.nitrosonic.database

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.helios57.nitrosonic.model.ShelfSort
import io.github.helios57.nitrosonic.model.SkipLengths
import java.io.IOException
import javax.inject.Inject
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * How this listener likes to hear books, whichever book it is. A book's own speed is the book's and
 * lives in `book_settings`.
 *
 * A file of its own, for the reason [CastPreferences] gives. Not cleared on sign-out: nothing here
 * comes from a server or names anything on one.
 */
@Singleton
class ListeningSettings @Inject constructor(
  @ListeningPreferences private val dataStore: DataStore<Preferences>,
) {

  private val stored: Flow<Preferences> = dataStore.data
    .catch { cause -> if (cause is IOException) emit(emptyPreferences()) else throw cause }

  val skipLengths: Flow<SkipLengths> = stored.map(::readSkipLengths).distinctUntilChanged()

  val shelfSort: Flow<ShelfSort> = stored.map(::readShelfSort).distinctUntilChanged()

  suspend fun setSkipLengths(lengths: SkipLengths) {
    dataStore.edit { preferences ->
      preferences[SKIP_BACK_SECONDS] = lengths.backSeconds
      preferences[SKIP_FORWARD_SECONDS] = lengths.forwardSeconds
    }
  }

  suspend fun setShelfSort(sort: ShelfSort) {
    dataStore.edit { preferences -> preferences[SHELF_SORT] = sort.name }
  }

  companion object {
    internal val SKIP_BACK_SECONDS = intPreferencesKey("skip_back_seconds")
    internal val SKIP_FORWARD_SECONDS = intPreferencesKey("skip_forward_seconds")
    internal val SHELF_SORT = stringPreferencesKey("shelf_sort")

    internal fun readSkipLengths(preferences: Preferences) = SkipLengths(
      backSeconds = SkipLengths.choiceOrDefault(preferences[SKIP_BACK_SECONDS]),
      forwardSeconds = SkipLengths.choiceOrDefault(preferences[SKIP_FORWARD_SECONDS]),
    )

    internal fun readShelfSort(preferences: Preferences): ShelfSort =
      ShelfSort.entries.firstOrNull { it.name == preferences[SHELF_SORT] } ?: ShelfSort.RECENT
  }
}

/** The DataStore behind [ListeningSettings]. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ListeningPreferences
