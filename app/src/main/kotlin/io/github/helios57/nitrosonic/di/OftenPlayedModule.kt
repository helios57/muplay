package io.github.helios57.nitrosonic.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import io.github.helios57.nitrosonic.database.OftenPlayedSettings
import io.github.helios57.nitrosonic.database.SongPlayRepository
import io.github.helios57.nitrosonic.media.OfflineDownloads
import io.github.helios57.nitrosonic.media.OftenPlayedPolicy
import io.github.helios57.nitrosonic.settings.OftenPlayedControl
import io.github.helios57.nitrosonic.settings.OftenPlayedSection
import io.github.helios57.nitrosonic.settings.OftenPlayedState
import io.github.helios57.nitrosonic.settings.SettingsSection
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Puts the often-played songs on the settings screen. Here because only `:app` may know both sides:
 * `:feature:settings` names no module that holds the audio or the counts.
 */
@Module
@InstallIn(SingletonComponent::class)
interface OftenPlayedModule {

  @Binds
  fun bindControl(control: OftenPlayedSongsControl): OftenPlayedControl

  @Binds
  @IntoSet
  fun bindSection(section: OftenPlayedSection): SettingsSection
}

@Singleton
class OftenPlayedSongsControl @Inject constructor(
  private val settings: OftenPlayedSettings,
  private val downloads: OfflineDownloads,
  plays: SongPlayRepository,
) : OftenPlayedControl {

  /** Never cancelled: a choice must outlive the screen it was made on. */
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  override val state: Flow<OftenPlayedState> =
    combine(settings.enabled, plays.usage()) { enabled, usage ->
      OftenPlayedState(enabled, usage.songs, usage.bytes)
    }

  override val maxBytes: Long = OftenPlayedPolicy.BUDGET_BYTES

  override fun setEnabled(enabled: Boolean) {
    scope.launch {
      settings.setEnabled(enabled)
      if (enabled) downloads.resume()
    }
  }

  override fun clear() {
    scope.launch { downloads.clearOftenPlayed() }
  }
}
