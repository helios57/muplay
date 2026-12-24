package io.github.helios57.nitrosonic.media

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * A real Media3 service with a queue of one item, whose session a test can take away. No two sessions
 * have the same item, so what is shown says which one it came from.
 *
 * The real service lets go of its session only as it ends, and a controller that is connected keeps
 * it from ending. What the controller sees is the same: the session is gone, the service ends with
 * the last connection to it, and the next one to connect finds another.
 */
@OptIn(UnstableApi::class)
class OneSessionService : MediaSessionService() {

  private var session: MediaSession? = null

  override fun onCreate() {
    super.onCreate()
    running = this
    openSession()
  }

  override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

  /** Main thread. For whoever connects before the service has ended there is another at once. */
  fun loseSession() {
    closeSession()
    openSession()
  }

  override fun onDestroy() {
    running = null
    closeSession()
    super.onDestroy()
  }

  private fun openSession() {
    session = MediaSession.Builder(this, OneItemPlayer("session-${++opened}")).setId("one-session").build()
  }

  private fun closeSession() {
    val old = session ?: return
    session = null
    if (isSessionAdded(old)) removeSession(old)
    old.release()
  }

  /** One item, and nothing that could play it. */
  private class OneItemPlayer(private val mediaId: String) : SimpleBasePlayer(Looper.getMainLooper()) {
    override fun getState(): State = State.Builder()
      .setAvailableCommands(
        Player.Commands.Builder()
          .addAll(Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE)
          .build(),
      )
      .setPlaylist(
        listOf(
          MediaItemData.Builder(mediaId)
            .setMediaItem(MediaItem.Builder().setMediaId(mediaId).build())
            .build(),
        ),
      )
      .build()
  }

  companion object {
    private var opened = 0

    /** The instance the system made, there being no other way to reach it. */
    @Volatile
    var running: OneSessionService? = null
      private set
  }
}
