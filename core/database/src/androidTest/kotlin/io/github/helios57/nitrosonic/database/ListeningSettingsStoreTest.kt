package io.github.helios57.nitrosonic.database

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import io.github.helios57.nitrosonic.model.ShelfSort
import io.github.helios57.nitrosonic.model.SkipLengths
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Test

/** On a file of its own; `DataModuleTest` has the shipped one. */
class ListeningSettingsStoreTest {

  private val file = File(
    ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir,
    "listening-${System.nanoTime()}.preferences_pb",
  )

  @After
  fun tearDown() {
    file.delete()
  }

  @Test
  fun whatIsSetIsWhatIsReadAndNeitherChoiceTouchesTheOther(): Unit = runBlocking {
    val settings = ListeningSettings(PreferenceDataStoreFactory.create { file })

    settings.setSkipLengths(SkipLengths(backSeconds = 10, forwardSeconds = 45))
    settings.setShelfSort(ShelfSort.TITLE)

    assertThat(settings.skipLengths.first()).isEqualTo(SkipLengths(10, 45))
    assertThat(settings.shelfSort.first()).isEqualTo(ShelfSort.TITLE)
  }

  @Test
  fun aDamagedFileIsTheDefaultsRatherThanACrash(): Unit = runBlocking {
    file.writeBytes(ByteArray(64) { 0x7f })
    val settings = ListeningSettings(PreferenceDataStoreFactory.create { file })

    assertThat(settings.skipLengths.first()).isEqualTo(SkipLengths())
    assertThat(settings.shelfSort.first()).isEqualTo(ShelfSort.RECENT)
  }
}
