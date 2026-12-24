package io.github.helios57.nitrosonic.media

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.helios57.nitrosonic.network.SubsonicClient
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What the screens are left with when the session they show goes away.
 *
 * A real `MediaController` against a real Media3 session, in [OneSessionService] and not in the
 * shipped service: that one cannot lose its session while something is connected to it. The only
 * thing arranged is where the connection's own `bindService` ends up. What the shipped service does
 * is `:app`'s `NitroPlaybackServiceTest`.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackConnectionTest {

  private val binds = AtomicInteger()

  @Volatile
  private var reachable = true

  private val context: Context = object : ContextWrapper(ApplicationProvider.getApplicationContext()) {
    override fun bindService(service: Intent, connection: ServiceConnection, flags: Int): Boolean {
      binds.incrementAndGet()
      // Not there, rather than refused here: the system keeps the connection of a failed bind too,
      // and Media3 gives it back.
      val stand = if (reachable) "OneSessionService" else "NoSuchService"
      val redirected = Intent(MediaSessionService.SERVICE_INTERFACE)
        .setClassName(this, "io.github.helios57.nitrosonic.media.$stand")
      return super.bindService(redirected, connection, flags)
    }
  }

  private val screen = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private lateinit var credentials: File
  private lateinit var connection: PlaybackConnection

  @Before
  fun setUp() {
    // Never asked: nothing here has a cover.
    val nobody = SubsonicClient(SubsonicCredentials("http://localhost:1", "nobody", "nothing"))
    val (provider, file) = fixedSubsonicSourceProvider(context, nobody)
    credentials = file
    connection = PlaybackConnection(context, ArtworkUrls(provider))
  }

  @After
  fun tearDown() {
    screen.cancel()
    if (::connection.isInitialized) onMain { connection.release() }
    if (::credentials.isInitialized) credentials.delete()
  }

  @Test
  fun aScreenThatIsWatchingIsShownTheSessionThatComesAfterALostOne() {
    openAScreen()
    val lost = connect()
    val before = awaitShown { it != null }

    loseTheSession()

    val after = awaitShown { it != null && it != before }
    assertThat(connect()).describedAs("the controller handed out now").isNotSameAs(lost)
    // It has no title, and a queue of rows that all say so is one nobody can use.
    assertThat(connection.queue.value.items.map { it.title }).containsExactly(after)
  }

  @Test
  fun aSessionLostWhileNobodyWatchesIsLeftAloneUntilAScreenOpens() {
    connect()
    val before = awaitCurrent { it != null }

    loseTheSession()

    awaitCurrent { it == null }
    assertThat(connection.state.value).isEqualTo(PlaybackState.NOTHING_PLAYING)
    assertThat(connection.queue.value).isEqualTo(QueueSnapshot.EMPTY)
    // Connecting again here is what kept a service alive that nobody listened to.
    assertThat(binds.get()).isEqualTo(1)

    openAScreen()

    awaitShown { it != null && it != before }
    assertThat(binds.get()).isEqualTo(2)
  }

  @Test
  fun aConnectionThatFailsIsTriedAgainByTheNextToAsk() {
    reachable = false
    assertThat(runCatching { connect() }.isFailure).isTrue()
    assertThat(runCatching { connect() }.isFailure).isTrue()
    assertThat(binds.get()).isEqualTo(2)

    reachable = true
    connect()

    assertThat(connection.mediaId.value).isNotNull()
  }

  /** Collects what a screen collects, for as long as the test runs. */
  private fun openAScreen() {
    screen.launch { connection.state.collect { } }
  }

  private fun connect(): MediaController = runBlocking { withTimeout(TIMEOUT_MS) { connection.controller() } }

  private fun loseTheSession() = onMain { OneSessionService.running!!.loseSession() }

  private fun awaitShown(isIt: (String?) -> Boolean): String? = runBlocking {
    withTimeout(TIMEOUT_MS) { connection.state.first { isIt(it.mediaId) }.mediaId }
  }

  /** Without watching [PlaybackConnection.state], which is what a screen does. */
  private fun awaitCurrent(isIt: (String?) -> Boolean): String? = runBlocking {
    withTimeout(TIMEOUT_MS) { connection.mediaId.first(isIt) }
  }

  private fun onMain(block: () -> Unit) =
    InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

  private companion object {
    const val TIMEOUT_MS = 15_000L
  }
}
