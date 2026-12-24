package io.github.helios57.nitrosonic.database

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import io.github.helios57.nitrosonic.model.Album
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class AlbumSortTest {

  private fun album(id: String, artist: String? = null, addedAt: Long? = null) = Album(
    id = id, libraryId = 1, name = id, artistId = null, artistName = artist, coverArtId = null,
    songCount = 1, durationSeconds = 1, addedAtEpochMs = addedAt,
  )

  private fun ids(byName: List<Album>, sort: AlbumSort, lastPlayed: Map<String, Long> = emptyMap()) =
    sortedAlbums(byName, sort, lastPlayed).map { it.id }

  @Test
  fun `by name is the order the albums came in`() {
    val albums = listOf(album("a", "Z", 1), album("b", "Y", 2), album("c", "X", 3))

    assertThat(ids(albums, AlbumSort.NAME, mapOf("c" to 9L))).containsExactly("a", "b", "c")
  }

  @Test
  fun `by artist ignores case, keeps one artist's albums by name, and ends with those without one`() {
    val albums = listOf(
      album("a", "zappa"), album("b"), album("c", "Björk"), album("d", " abba"), album("e", "Zappa"),
    )

    assertThat(ids(albums, AlbumSort.ARTIST)).containsExactly("d", "c", "a", "e", "b")
  }

  @Test
  fun `recently added starts with the newest and ends with those of unknown date`() {
    val albums = listOf(album("a", addedAt = 5), album("b"), album("c", addedAt = 9), album("d", addedAt = 5))

    assertThat(ids(albums, AlbumSort.RECENTLY_ADDED)).containsExactly("c", "a", "d", "b")
  }

  @Test
  fun `recently played starts with the last one and keeps the rest by name`() {
    val albums = listOf(album("a"), album("b"), album("c"), album("d"))

    assertThat(ids(albums, AlbumSort.RECENTLY_PLAYED, mapOf("c" to 7L, "b" to 8L)))
      .containsExactly("b", "c", "a", "d")
  }

  // ---- The setting ------------------------------------------------------------------------------

  private class MemoryStore : DataStore<Preferences> {
    val current = MutableStateFlow(emptyPreferences())
    override val data: Flow<Preferences> = current
    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
      transform(current.value).also { current.value = it }
  }

  @Test
  fun `albums are by name until another order is chosen, and that one stays`() = runTest {
    val store = MemoryStore()
    assertThat(AlbumSortSettings(store).sort.first()).isEqualTo(AlbumSort.NAME)

    AlbumSort.entries.forEach { sort ->
      AlbumSortSettings(store).set(sort)
      assertThat(AlbumSortSettings(store).sort.first()).isEqualTo(sort)
    }
  }

  @Test
  fun `an order this version does not know is by name`() {
    assertThat(AlbumSortSettings.readSort(mutablePreferencesOf(AlbumSortSettings.SORT to "BY_COLOUR")))
      .isEqualTo(AlbumSort.NAME)
  }

  @Test
  fun `what is stored keeps its name`() {
    assertThat(AlbumSortSettings.SORT.name).isEqualTo("album_sort")
    assertThat(AlbumSort.entries.map { it.name })
      .containsExactly("NAME", "ARTIST", "RECENTLY_ADDED", "RECENTLY_PLAYED")
  }

  @Test
  fun `a file that cannot be read is by name instead of failing`() = runTest {
    val broken = object : DataStore<Preferences> {
      override val data: Flow<Preferences> = flow { throw IOException("damaged") }
      override suspend fun updateData(transform: suspend (Preferences) -> Preferences) =
        throw IOException("damaged")
    }

    assertThat(AlbumSortSettings(broken).sort.first()).isEqualTo(AlbumSort.NAME)
  }
}
