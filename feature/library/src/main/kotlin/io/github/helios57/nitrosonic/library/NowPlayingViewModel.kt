package io.github.helios57.nitrosonic.library

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.helios57.nitrosonic.media.PlaybackConnection
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** Which song the player has now, for the lists that mark it. Null while there is none. */
@HiltViewModel
class NowPlayingViewModel(val songId: StateFlow<String?>) : ViewModel() {

  @Inject
  constructor(connection: PlaybackConnection) : this(connection.mediaId)
}
