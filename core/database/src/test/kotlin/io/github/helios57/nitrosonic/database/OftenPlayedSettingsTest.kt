package io.github.helios57.nitrosonic.database

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class OftenPlayedSettingsTest {

  private class MemoryStore(initial: Preferences = emptyPreferences()) : DataStore<Preferences> {
    val current = MutableStateFlow(initial)
    override val data: Flow<Preferences> = current
    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
      transform(current.value).also { current.value = it }
  }

  @Test
  fun `keeping often played songs is on until somebody turns it off`() = runTest {
    val settings = OftenPlayedSettings(MemoryStore())

    assertThat(settings.enabled.first()).isTrue()
    settings.setEnabled(false)
    assertThat(settings.enabled.first()).isFalse()
    settings.setEnabled(true)
    assertThat(settings.enabled.first()).isTrue()
  }

  @Test
  fun `the stored value is what comes back`() {
    val off = mutablePreferencesOf(OftenPlayedSettings.ENABLED to false)

    assertThat(OftenPlayedSettings.readEnabled(off)).isFalse()
    assertThat(OftenPlayedSettings.readEnabled(emptyPreferences())).isTrue()
  }

  @Test
  fun `the choice is stored under the name the next version will look for`() {
    assertThat(OftenPlayedSettings.ENABLED.name).isEqualTo("keep_often_played_songs")
  }

  @Test
  fun `a file that cannot be read answers the default instead of failing`() = runTest {
    val broken = object : DataStore<Preferences> {
      override val data: Flow<Preferences> = flow { throw IOException("damaged") }
      override suspend fun updateData(transform: suspend (Preferences) -> Preferences) =
        throw IOException("damaged")
    }

    assertThat(OftenPlayedSettings(broken).enabled.first()).isTrue()
  }

  @Test
  fun `anything but an unreadable file is not hidden`() = runTest {
    val broken = object : DataStore<Preferences> {
      override val data: Flow<Preferences> = flow { error("a defect") }
      override suspend fun updateData(transform: suspend (Preferences) -> Preferences) =
        error("a defect")
    }

    val outcome = runCatching { OftenPlayedSettings(broken).enabled.first() }

    assertThat(outcome.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
  }
}
