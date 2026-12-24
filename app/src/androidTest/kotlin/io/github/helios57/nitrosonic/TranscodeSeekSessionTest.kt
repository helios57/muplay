package io.github.helios57.nitrosonic

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.helios57.nitrosonic.database.CredentialStoreEntryPoint
import io.github.helios57.nitrosonic.media.PlaybackConnection
import io.github.helios57.nitrosonic.media.PlaybackEntryPoint
import io.github.helios57.nitrosonic.media.PlaybackLauncher
import io.github.helios57.nitrosonic.model.Song
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import io.github.helios57.nitrosonic.network.SubsonicClient
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A transcoded seek **over the session**, from a real `MediaController` bound to the real
 * `NitroPlaybackService`.
 *
 * ### The layer this exists for, and why `:core:media`'s suite cannot cover it
 *
 * `TranscodeSeekPlaybackTest` builds a `NitroPlayer` and calls `seekTo` on it directly. That proves
 * the seam, and it proves nothing about the two things between the seam and a user's finger:
 *
 *  * **`MediaControllerImplBase.seekTo(long)` starts with
 *    `if (!isPlayerCommandAvailable(COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) return;`** -- read off the
 *    1.11.0 bytecode. The set it checks is the one the *session pushed to it*, which the session
 *    takes from a `Player.Listener` callback carrying the **wrapped** player's commands. A
 *    `ForwardingPlayer` that answers differently has to say so itself, or every seek from the app's
 *    own UI is dropped in silence.
 *  * **`QueueRepository` is the only place `TranscodeOffsetSupport.refreshIfUnknown()` runs.**
 *    Without it the gate answers "not supported" forever and the seek is withdrawn -- correct
 *    behaviour for a server that cannot do it, and a silent removal of the whole feature here.
 *    (It ran in `NitroPlaybackService.onCreate` first, which is *earlier than signing in*: the service
 *    is created the moment anything binds a `MediaController`, the negotiation failed, and nothing
 *    retried it. Measured -- this test and the journey both went red.)
 *
 * Both failures look identical from a journey test: the bar moves and the readout does not. This
 * class is where they are told apart, which is why it asserts the command set *before* it asserts
 * the position.
 *
 * **No stream URL is ever read.** They carry `u`, `s=salt` and `t=md5(password+salt)`.
 */
@RunWith(AndroidJUnit4::class)
class TranscodeSeekSessionTest {

  private lateinit var context: Context
  private lateinit var connection: PlaybackConnection
  private lateinit var controller: MediaController
  private lateinit var opus: Song

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    val client = SubsonicClient(SubsonicCredentials(NAVIDROME_URL, USERNAME, PASSWORD))
    runBlocking {
      credentialStore().save(SubsonicCredentials(NAVIDROME_URL, USERNAME, PASSWORD))
      opus = client.getRandomSongs(musicFolderId = MUSIC_LIBRARY_ID, size = 500)
        .single { it.suffix.equals(OPUS_SUFFIX, ignoreCase = true) }
    }
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      connection = PlaybackConnection(context, appArtworkUrls())
    }
    controller = runBlocking { connection.controller() }
    // `TranscodeSeekJourneyTest` leaves this very song playing, half a minute in, and a wait for a
    // position is met by that before the queue asked for here has begun.
    onMain {
      controller.stop()
      controller.clearMediaItems()
    }
    awaitState("the queue of the class before to be gone") {
      onMain { controller.mediaItemCount == 0 && controller.currentPosition == 0L }
    }
  }

  /**
   * Guarded, for the reason `CLAUDE.md` records against `GaplessTest`: a teardown that throws
   * replaces the real failure with its own. [setUp] here reaches the network before it assigns
   * either of these -- `getRandomSongs(...).single { ... }` throws if the corpus ever holds no Opus
   * fixture or two of them, which is the exact change that broke `GaplessTest`'s hardcoded count --
   * so the failure a reader needs to see is the one from `setUp`, not this.
   */
  @After
  fun tearDown() {
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      // Each guarded on its own rather than behind one early return: [connection] is assigned
      // before [controller], so a failure between them leaves a real session to release.
      if (::controller.isInitialized) {
        controller.stop()
        controller.clearMediaItems()
      }
      if (::connection.isInitialized) connection.release()
    }
  }

  /**
   * The session offers the seek on a forced transcode, and a seek made through it lands.
   *
   * The player is **paused** before the seek and the pause is asserted, so nothing here can be
   * satisfied by playback advancing on its own: a stopped clock cannot reach twenty-four seconds,
   * and the fixture is thirty seconds long so even a running one could not inside the bound below.
   */
  @Test
  fun aControllerCanSeekAForcedTranscodeAndTheSessionReportsWhereItLanded() {
    runBlocking { playbackLauncher().play(listOf(opus), 0) }
    awaitPositionAtLeast(500L)

    // First: the command reached the controller at all. Without this the position assertion below
    // fails identically whether the seek was refused here or performed and mis-reported.
    assertThat(onMain { controller.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) })
      .describedAs("the session's own answer for a forced transcode")
      .isTrue

    onMain { controller.pause() }
    awaitState("the controller to report paused") { !onMain { controller.isPlaying } }
    val whilePaused = onMain { controller.currentPosition }
    Thread.sleep(PAUSE_OBSERVATION_MS)
    assertThat(onMain { controller.currentPosition })
      .describedAs("the position ${PAUSE_OBSERVATION_MS}ms after pausing")
      .isEqualTo(whilePaused)

    onMain { controller.seekTo(SEEK_TARGET_MS) }

    awaitState("the session to report the seek", SEEK_SETTLE_MS) {
      onMain { controller.currentPosition } >= SEEK_TARGET_MS - POSITION_SLACK_MS
    }
    assertThat(onMain { controller.currentPosition })
      .describedAs("the position the session reports after a seek to ${SEEK_TARGET_MS}ms")
      .isBetween(SEEK_TARGET_MS - POSITION_SLACK_MS, SEEK_TARGET_MS + POSITION_SLACK_MS)
    // ...and the duration is never what is *left* of the re-issued stream.
    //
    // Deliberately "unknown, or the whole track's" and not "the whole track's", and the weakening
    // is a measurement rather than a hedge. Whether a duration exists at all here is decided two
    // layers away from this app: a transcode Navidrome produces live carries no `Content-Length`,
    // so the extractor has none -- and warming that entry on the *server* is not enough either,
    // because the app's own persistent `CacheDataSource` can replay an offset stream it first
    // recorded with an unknown length. Both were measured on `muplay37`: `C.TIME_UNSET` after
    // warming the (track, 192 kbps, 24 s) key through the container to `Accept-Ranges: bytes`.
    //
    // What this rules out is the failure the override exists for -- reporting the **six seconds
    // left** of the re-issued stream as the track's length -- and it rules it out on every run
    // where a length is known at all. The deterministic gate is one layer down, in
    // `TranscodeSeekPlaybackTest.aReissuedTranscodeReportsTheWholeTracksDuration`, which builds a
    // fresh `SimpleCache` per player and so always reaches the warm server response.
    val duration = onMain { controller.duration }
    assertThat(duration)
      .describedAs("the duration the session reports after a seek to ${SEEK_TARGET_MS}ms")
      .satisfiesAnyOf(
        { assertThat(it).isEqualTo(C.TIME_UNSET) },
        {
          assertThat(it).isBetween(
            FIXTURE_DURATION_MS - DURATION_SLACK_MS,
            FIXTURE_DURATION_MS + DURATION_SLACK_MS,
          )
        },
      )
  }

  private fun awaitPositionAtLeast(positionMs: Long) =
    awaitState("the position to reach ${positionMs}ms") {
      onMain { controller.currentPosition } >= positionMs
    }

  private fun awaitState(description: String, timeoutMs: Long = TIMEOUT_MS, condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
      if (condition()) return
      Thread.sleep(POLL_MS)
    }
    throw AssertionError(
      "timed out after ${timeoutMs}ms waiting for $description; " +
        "state=${onMain { controller.playbackState }} " +
        "isPlaying=${onMain { controller.isPlaying }} " +
        "position=${onMain { controller.currentPosition }} " +
        "duration=${onMain { controller.duration }} " +
        "canSeek=${onMain { controller.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) }} " +
        "error=${onMain { controller.playerError }}",
    )
  }

  private fun <T> onMain(block: () -> T): T {
    if (Looper.myLooper() == Looper.getMainLooper()) return block()
    var result: Any? = null
    var thrown: Throwable? = null
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      runCatching(block).onSuccess { result = it }.onFailure { thrown = it }
    }
    thrown?.let { throw it }
    @Suppress("UNCHECKED_CAST")
    return result as T
  }

  /**
   * The app's own [PlaybackLauncher], and **not** `PlaybackLauncher(queueRepository(), connection)`.
   *
   * That hand construction is what this class shipped with, and it took the launcher's then
   * default, the inert `TranscodeSeekSupport.None` -- so `refreshIfUnknown()` was never called at
   * all. `QueueRepository` asks now, and has no such default. The gate then answered "not supported", `NitroPlayer` withdrew the seek command,
   * and `MediaControllerImplBase.seekTo` returned before the player was reached. Measured alone:
   * `NitroPlayer.seekTo` never ran, and the assertion that failed was the position rather than the
   * command -- the diagnostic this class's `describedAs` chain exists to separate, defeated by the
   * one line that fed it.
   *
   * It passed in a full suite because `TranscodeOffsetSupport` is a `@Singleton` and some earlier
   * class had negotiated through the real one first. See `PlaybackEntryPoint.playbackLauncher`.
   */
  private fun playbackLauncher() =
    EntryPointAccessors.fromApplication(context, PlaybackEntryPoint::class.java).playbackLauncher()

  private fun credentialStore() =
    EntryPointAccessors.fromApplication(context, CredentialStoreEntryPoint::class.java)
      .credentialStore()

  private companion object {
    /** Reached from inside the emulator via `adb reverse tcp:4533 tcp:4533`. */
    const val NAVIDROME_URL = "http://localhost:4533"
    const val USERNAME = "admin"
    const val PASSWORD = "testpass"
    const val MUSIC_LIBRARY_ID = 1
    const val OPUS_SUFFIX = "opus"

    /** Into the fixture's loud third region, and twenty-four seconds a paused clock cannot reach. */
    const val SEEK_TARGET_MS = 24_000L
    const val POSITION_SLACK_MS = 1_500L

    const val FIXTURE_DURATION_MS = 30_000L
    const val DURATION_SLACK_MS = 3_000L

    /** Bounded far under the twenty-four seconds ordinary playback would need to get there. */
    const val SEEK_SETTLE_MS = 5_000L

    /** Longer than a position update's own cadence, so a running clock would have moved. */
    const val PAUSE_OBSERVATION_MS = 1_500L

    const val TIMEOUT_MS = 30_000L
    const val POLL_MS = 50L
  }
}
