package io.github.helios57.nitrosonic.media

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import java.io.File
import okhttp3.OkHttpClient

/** A real session over the player the app ships, that a test may fill, edit and look into. */
@OptIn(UnstableApi::class)
class QueueOnlyService : MediaSessionService() {

  private lateinit var session: MediaSession
  private lateinit var mediaDir: File
  private lateinit var cache: Cache

  val player: ExoPlayer get() = session.player as ExoPlayer

  override fun onCreate() {
    super.onCreate()
    mediaDir = File(cacheDir, "queue-only-${System.nanoTime()}")
    cache = MediaCache.create(this, mediaDir)
    val player = NitroPlayerFactory(
      context = this,
      dataSourceFactory = NitrosonicDataSourceFactory(OkHttpClient(), cache),
      loadErrorPolicy = NavidromeLoadErrorHandlingPolicy(),
      resumePolicy = NeverResume,
    ).createExoPlayer()
    session = MediaSession.Builder(this, player).setId("queue-only").build()
    running = this
  }

  override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session

  override fun onDestroy() {
    running = null
    val player = player
    session.release()
    player.release()
    cache.release()
    mediaDir.deleteRecursively()
    super.onDestroy()
  }

  companion object {
    @Volatile
    var running: QueueOnlyService? = null
      private set
  }
}
