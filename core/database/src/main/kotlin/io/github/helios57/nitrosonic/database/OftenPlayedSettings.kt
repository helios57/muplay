package io.github.helios57.nitrosonic.database

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import java.io.IOException
import javax.inject.Inject
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

/**
 * Whether songs that are played often are kept on the phone. A choice about this phone's storage,
 * not about an account, so signing out does not reset it -- which is also why it has a file of its
 * own: `CredentialStore.clear()` empties the credentials file whole.
 */
@Singleton
class OftenPlayedSettings @Inject constructor(
  @PlaybackPreferences private val dataStore: DataStore<Preferences>,
) {

  val enabled: Flow<Boolean> = dataStore.data
    // An unreadable file is answered with the default: a preference is no reason to stop playback.
    .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
    .map(::readEnabled)

  suspend fun setEnabled(enabled: Boolean) {
    dataStore.edit { it[ENABLED] = enabled }
  }

  companion object {
    const val DEFAULT_ENABLED = true

    internal val ENABLED = booleanPreferencesKey("keep_often_played_songs")

    internal fun readEnabled(preferences: Preferences): Boolean =
      preferences[ENABLED] ?: DEFAULT_ENABLED
  }
}

/** The DataStore for choices about playback on this phone, over `playback.preferences_pb`. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class PlaybackPreferences
