package io.github.helios57.nitrosonic.media

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.Cache
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What counts as a play, on a real player.
 *
 * Every item is twenty seconds of silence that *claims* to last [CLAIMED_MS], so a play counts after
 * [ENOUGH_MS] and playback cannot reach the end of anything while a test waits.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class PlayCounterTest {

  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val scope =
    CoroutineScope(SupervisorJob() + Handler(Looper.getMainLooper()).asCoroutineDispatcher())
  private val harnesses = mutableListOf<PlayerHarness>()

  private lateinit var dir: File
  private lateinit var cache: Cache
  private lateinit var server: MockWebServer
  private lateinit var harness: PlayerHarness
  private lateinit var counter: PlayCounter

  /** Main thread only: `played` a song, or `left` one that had been. */
  private val events = mutableListOf<String>()

  @Before
  fun setUp() {
    dir = File(context.cacheDir, "play-counter-test-${System.nanoTime()}")
    cache = MediaCache.create(context, dir, database = StandaloneDatabaseProvider(context))
    server = MockWebServer()
    server.dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse =
        MockResponse.Builder().addHeader("Content-Type", "audio/wav").body(Buffer().write(SILENCE)).build()
    }
    server.start()
    harness = player()
    counter = PlayCounter(scope, { events += "played $it" }, { events += "left" })
    harness.onMain { counter.attach(harness.player) }
  }

  @After
  fun tearDown() {
    if (::counter.isInitialized) harness.onMain { counter.stop() }
    scope.cancel()
    harnesses.forEach { it.release() }
    if (::server.isInitialized) server.close()
    if (::cache.isInitialized) cache.release()
    if (::dir.isInitialized) dir.deleteRecursively()
  }

  @Test
  fun aSongCountsOnceWhenEnoughOfItWasHeard() {
    play(song("a"))
    harness.awaitPositionAtLeast(ENOUGH_MS / 2)
    assertThat(events()).describedAs("too early").isEmpty()

    harness.awaitPositionAtLeast(ENOUGH_MS * 3)
    assertThat(events()).containsExactly("played a")

    harness.onMain { harness.player.clearMediaItems() }
    harness.await("the song to be left") { events == listOf("played a", "left") }
  }

  @Test
  fun aSkippedSongDoesNotCountAndTheNextOneStartsFromNothing() {
    play(song("a"), song("b"))
    harness.awaitPositionAtLeast(ENOUGH_MS / 2)

    harness.onMain { harness.player.seekToNextMediaItem() }
    harness.awaitPositionAtLeast(ENOUGH_MS * 3 / 4)
    assertThat(events()).describedAs("half of one and three quarters of the other").isEmpty()

    harness.awaitPositionAtLeast(ENOUGH_MS * 2)
    assertThat(events()).containsExactly("played b")
  }

  @Test
  fun draggingTheBarToTheEndIsNotListening() {
    play(song("a"))
    harness.awaitPositionAtLeast(200)

    harness.onMain { harness.player.seekTo(SILENCE_MS - 500) }
    harness.awaitEnded()

    assertThat(events()).isEmpty()
  }

  @Test
  fun aPausedSongIsNotBeingHeard() {
    play(song("a"))
    harness.awaitPositionAtLeast(ENOUGH_MS / 2)
    harness.onMain { harness.player.pause() }
    Thread.sleep(ENOUGH_MS * 2)
    assertThat(events()).describedAs("while paused").isEmpty()

    harness.onMain { harness.player.play() }
    harness.await("the rest to be heard") { events == listOf("played a") }
  }

  @Test
  fun startingTheSongAgainIsAnotherPlayAndLookingForASpotInItIsNot() {
    play(song("a"))
    harness.await("the first play") { events == listOf("played a") }

    harness.onMain { harness.player.seekTo(PlayCountPolicy.RESTART_MS + 1_000) }
    harness.awaitPositionAtLeast(PlayCountPolicy.RESTART_MS + 1_000 + ENOUGH_MS * 2)
    assertThat(events()).describedAs("after a seek").containsExactly("played a")

    harness.onMain { harness.player.seekTo(0) }
    harness.await("the second play") { events == listOf("played a", "left", "played a") }
  }

  @Test
  fun seekingInATranscodeIsStillTheSamePlay() {
    play(song("a"))
    harness.await("the first play") { events == listOf("played a") }

    // What `NitroPlayer` does to seek in a stream that cannot: the same song, from another offset.
    harness.onMain {
      harness.player.replaceMediaItem(0, song("a", offsetMs = 60_000))
      harness.player.seekTo(0, 0L)
      harness.player.prepare()
    }
    harness.awaitPositionAtLeast(60_000 + ENOUGH_MS * 2)

    assertThat(events()).containsExactly("played a")
  }

  @Test
  fun aSongOnRepeatCountsEveryTime() {
    play(song("a"))
    harness.onMain { harness.player.repeatMode = Player.REPEAT_MODE_ONE }
    harness.await("the first play") { events == listOf("played a") }

    harness.onMain { harness.player.seekTo(SILENCE_MS - 300) }

    harness.await("the second play") { events == listOf("played a", "left", "played a") }
  }

  @Test
  fun anAudiobookNeverCounts() {
    play(song("chapter", mediaType = MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER))
    harness.awaitPositionAtLeast(ENOUGH_MS * 2)

    assertThat(events()).isEmpty()
  }

  @Test
  fun aSongThatMovesToASpeakerIsOnePlay() {
    val speaker = player()
    play(song("a"))
    harness.awaitPositionAtLeast(ENOUGH_MS / 2)

    harness.onMain {
      harness.player.pause()
      start(speaker, song("a"))
      counter.attach(speaker.player)
    }
    speaker.awaitPositionAtLeast(ENOUGH_MS * 3 / 4)
    assertThat(events()).describedAs("both halves together").containsExactly("played a")

    harness.onMain { harness.player.play() }
    harness.awaitPositionAtLeast(ENOUGH_MS * 2)
    assertThat(events()).describedAs("the phone is no longer the one to follow").containsExactly("played a")
  }

  @Test
  fun aServiceThatStopsLeavesTheSong() {
    play(song("a"))
    harness.await("the play") { events == listOf("played a") }

    harness.onMain { counter.stop() }

    assertThat(events()).containsExactly("played a", "left")
  }

  private fun events(): List<String> = harness.onMain { events.toList() }

  private fun play(vararg items: MediaItem) = harness.onMain { start(harness, *items) }

  private fun start(on: PlayerHarness, vararg items: MediaItem) {
    on.player.setMediaItems(items.toMutableList())
    on.player.prepare()
    on.player.play()
  }

  private fun song(
    id: String,
    mediaType: Int = MediaMetadata.MEDIA_TYPE_MUSIC,
    offsetMs: Long = 0,
  ): MediaItem = MediaItem.Builder()
    .setMediaId(id)
    .setUri(server.url("/$id.wav").toString())
    .setCustomCacheKey(id)
    .setMediaMetadata(
      MediaMetadata.Builder()
        .setMediaType(mediaType)
        .setDurationMs(CLAIMED_MS)
        .setExtras(Bundle().apply { putLong(MediaItems.KEY_TIME_OFFSET_MS, offsetMs) })
        .build(),
    )
    .build()

  /** The seam and not the bare player: it is what the session drives and what knows the offset. */
  private fun player(): PlayerHarness {
    val factory = NitroPlayerFactory(
      context = context,
      dataSourceFactory = NitrosonicDataSourceFactory(OkHttpClient(), cache),
      loadErrorPolicy = NavidromeLoadErrorHandlingPolicy(),
      resumePolicy = NeverResume,
    )
    lateinit var created: PlayerHarness
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      created = PlayerHarness(factory.create())
    }
    return created.also(harnesses::add)
  }

  private companion object {
    const val CLAIMED_MS = 6_000L
    const val ENOUGH_MS = CLAIMED_MS / 2
    const val SILENCE_MS = 20_000L
    const val SAMPLE_RATE_HZ = 8_000

    /** 16-bit mono PCM; a new buffer is all zeroes, which is the silence. */
    val SILENCE: ByteArray = (SILENCE_MS * SAMPLE_RATE_HZ / 1_000).toInt().let { samples ->
      ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVEfmt ".toByteArray())
        .putInt(16).putShort(1).putShort(1).putInt(SAMPLE_RATE_HZ).putInt(SAMPLE_RATE_HZ * 2)
        .putShort(2).putShort(16).put("data".toByteArray()).putInt(samples * 2)
        .array()
    }
  }
}
