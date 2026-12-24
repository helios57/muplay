package io.github.helios57.nitrosonic.database

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import io.github.helios57.nitrosonic.model.ShelfSort
import io.github.helios57.nitrosonic.model.SkipLengths
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** What an empty, an older or a damaged file means. `ListeningSettingsStoreTest` has the storing. */
class ListeningSettingsTest {

  @Test
  fun `nothing stored is thirty seconds each way and the most recent book first`() {
    assertThat(ListeningSettings.readSkipLengths(emptyPreferences())).isEqualTo(SkipLengths(30, 30))
    assertThat(ListeningSettings.readShelfSort(emptyPreferences())).isEqualTo(ShelfSort.RECENT)
  }

  @Test
  fun `each length is read from its own key`() {
    val stored = mutablePreferencesOf(
      ListeningSettings.SKIP_BACK_SECONDS to 15,
      ListeningSettings.SKIP_FORWARD_SECONDS to 60,
    )

    assertThat(ListeningSettings.readSkipLengths(stored)).isEqualTo(SkipLengths(15, 60))
  }

  @Test
  fun `a value this version does not know is the default rather than a crash`() {
    val stored = mutablePreferencesOf(
      ListeningSettings.SKIP_BACK_SECONDS to 0,
      ListeningSettings.SHELF_SORT to "NARRATOR",
    )

    assertThat(ListeningSettings.readSkipLengths(stored).backSeconds).isEqualTo(30)
    assertThat(ListeningSettings.readShelfSort(stored)).isEqualTo(ShelfSort.RECENT)
  }

  @Test
  fun `the names on disk are pinned, because a rename forgets the choice on upgrade`() {
    val stored = mutablePreferencesOf(ListeningSettings.SHELF_SORT to "AUTHOR")

    assertThat(ListeningSettings.readShelfSort(stored)).isEqualTo(ShelfSort.AUTHOR)
    assertThat(
      listOf(
        ListeningSettings.SKIP_BACK_SECONDS.name,
        ListeningSettings.SKIP_FORWARD_SECONDS.name,
        ListeningSettings.SHELF_SORT.name,
      ),
    ).containsExactly("skip_back_seconds", "skip_forward_seconds", "shelf_sort")
    assertThat(ShelfSort.entries.map { it.name }).containsExactly("RECENT", "TITLE", "AUTHOR")
  }
}
