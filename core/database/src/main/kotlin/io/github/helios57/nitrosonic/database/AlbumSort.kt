package io.github.helios57.nitrosonic.database

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.helios57.nitrosonic.model.Album
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

/** What the album list is sorted by. The names are stored, so renaming one forgets a choice. */
enum class AlbumSort { NAME, ARTIST, RECENTLY_ADDED, RECENTLY_PLAYED }

/**
 * [byName] in the order of [sort].
 *
 * [byName] is sorted by name already and every sort here is stable, so equal albums stay in that
 * order. An album without the thing that is sorted by -- never played, no artist -- comes last.
 *
 * @param lastPlayed when each album was last played, by album id. Only [AlbumSort.RECENTLY_PLAYED]
 *   looks at it.
 */
internal fun sortedAlbums(byName: List<Album>, sort: AlbumSort, lastPlayed: Map<String, Long>): List<Album> =
  when (sort) {
    AlbumSort.NAME -> byName
    AlbumSort.ARTIST -> byName
      .map { album -> album to album.artistName?.let(MirrorMapper::sortKey) }
      .sortedWith(compareBy(nullsLast<String>()) { it.second })
      .map { (album, _) -> album }
    AlbumSort.RECENTLY_ADDED -> byName.sortedByDescending { it.addedAtEpochMs ?: Long.MIN_VALUE }
    AlbumSort.RECENTLY_PLAYED -> byName.sortedByDescending { lastPlayed[it.id] ?: Long.MIN_VALUE }
  }

/** The album order the listener chose. About this phone, so signing out does not reset it. */
@Singleton
class AlbumSortSettings @Inject constructor(
  @PlaybackPreferences private val dataStore: DataStore<Preferences>,
) {

  val sort: Flow<AlbumSort> = dataStore.data
    .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
    .map(::readSort)

  suspend fun set(sort: AlbumSort) {
    dataStore.edit { it[SORT] = sort.name }
  }

  companion object {
    internal val SORT = stringPreferencesKey("album_sort")

    internal fun readSort(preferences: Preferences): AlbumSort =
      AlbumSort.entries.firstOrNull { it.name == preferences[SORT] } ?: AlbumSort.NAME
  }
}
