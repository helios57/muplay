package io.github.helios57.nitrosonic.media

import android.content.Context
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What a **second** play of a song costs, for every way the first one can have gone.
 *
 * The server here answers the way Navidrome does: an original file has a length and honours
 * `Range`; a live transcode is chunked, has no length and answers a `Range` with the whole body.
 * [MediaCacheTest] covers the plain replay of an original; this covers the plays people really
 * make -- skipped half-way, started in the middle, transcoded -- and the error page Navidrome
 * sometimes sends with a 200.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class ReplayCacheTest {

  private val context = ApplicationProvider.getApplicationContext<Context>()
  private lateinit var dir: File
  private lateinit var cache: Cache
  private lateinit var server: MockWebServer
  private lateinit var audio: ByteArray

  /**
   * [audio] as a transcoder pipes it out: with no `Info` header saying where the audio ends, since
   * that can only be filled in afterwards. The player then learns it from the end of the stream.
   */
  private lateinit var transcode: ByteArray

  /** The `Range` each request carried, or `null` for a request for the whole thing. */
  private val ranges = CopyOnWriteArrayList<String?>()

  @Volatile private var answer: (RecordedRequest) -> MockResponse = ::original

  /** Which answers stop half-way, and stay stopped. */
  @Volatile private var stalls: (Request) -> Boolean = { false }

  @Before
  fun setUp() {
    audio = runBlocking { RealTrackBytes.oneMp3Track() }
    val header = Buffer().write(audio).run { maxOf(indexOf("Info".encodeUtf8()), indexOf("Xing".encodeUtf8())) }
    check(header > 0) { "the fixture has no header to take away" }
    transcode = audio.copyOf().also { it.fill(0, header.toInt(), header.toInt() + 4) }
    dir = File(context.cacheDir, "replay-test-${System.nanoTime()}")
    cache = MediaCache.create(context, dir, database = StandaloneDatabaseProvider(context))
    server = MockWebServer()
    server.dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse {
        ranges += request.headers["Range"]
        return answer(request)
      }
    }
    server.start()
  }

  @After
  fun tearDown() {
    if (::cache.isInitialized) cache.release()
    if (::dir.isInitialized) dir.deleteRecursively()
    if (::server.isInitialized) server.close()
  }

  @Test
  fun aSongSkippedHalfWayContinuesFromItsLastCachedByte() {
    stalls = { true }
    play { awaitPositionAtLeast(1_000) }
    val first = awaitBytesOfTheSkippedPlay()

    stalls = { false }
    play { awaitEnded() }

    assertThat(ranges).containsExactly(null, "bytes=$first-${audio.size - 1}")
    assertThat(playWithoutNetwork()).isEqualTo(audio)
  }

  @Test
  fun aSongStartedInTheMiddleOnlyEverFetchesWhatItIsMissing() {
    // Seeks while the start is still arriving, so the first play leaves a hole between the two.
    stalls = { it.header("Range") == null }
    play {
      awaitPositionAtLeast(300)
      onMain { player.seekTo(4_000) }
      awaitEnded()
    }
    val requests = ranges.size
    assertThat(cache.isCached(KEY, 0, audio.size.toLong())).describedAs("a hole is left").isFalse

    stalls = { false }
    play { awaitEnded() }
    assertThat(ranges.size).describedAs("the hole is fetched, once").isEqualTo(requests + 1)
    play { awaitEnded() }

    assertThat(ranges.size).describedAs("and then nothing is").isEqualTo(requests + 1)
    assertThat(playWithoutNetwork()).isEqualTo(audio)
  }

  @Test
  fun aTranscodeIsPlayedAgainWithoutTheNetwork() {
    answer = ::liveTranscode
    play { awaitEnded() }
    play { awaitEnded() }

    assertThat(ranges).describedAs("requests for two plays").containsExactly(null)
    assertThat(playWithoutNetwork()).isEqualTo(transcode)
  }

  @Test
  fun aTranscodeSkippedHalfWayIsStillTheWholeSongNextTime() {
    answer = ::liveTranscode
    stalls = { true }
    play { awaitPositionAtLeast(1_000) }
    awaitBytesOfTheSkippedPlay()

    // The live answer ignores the Range and sends everything; what is kept must not be shifted.
    stalls = { false }
    play { awaitEnded() }

    assertThat(ranges).hasSize(2)
    assertThat(playWithoutNetwork()).isEqualTo(transcode)
  }

  @Test
  fun aSeekInsideATranscodeKeepsNothingUnderAKeyNobodyWillAskForAgain() {
    val offsetKey = TranscodeSeek.cacheKeyFor(KEY, 2)
    answer = ::liveTranscode
    play(key = offsetKey) { awaitEnded() }

    assertThat(cache.keys).isEmpty()
  }

  @Test
  fun anErrorPageIsNotKeptAsTheSong() {
    answer = ::errorPage
    val failed = player()
    failed.onMain { start(failed, KEY) }
    failed.awaitPlaybackError()
    failed.release()

    answer = ::original
    play { awaitEnded() }

    assertThat(playWithoutNetwork()).isEqualTo(audio)
  }

  private fun original(request: RecordedRequest): MockResponse {
    val from = request.headers["Range"]?.removePrefix("bytes=")?.substringBefore('-')?.toInt()
    val builder = MockResponse.Builder()
      .addHeader("Content-Type", "audio/mpeg")
      .addHeader("Accept-Ranges", "bytes")
    return if (from == null) {
      builder.code(200).body(Buffer().write(audio)).build()
    } else {
      builder.code(206)
        .addHeader("Content-Range", "bytes $from-${audio.size - 1}/${audio.size}")
        .body(Buffer().write(audio, from, audio.size - from))
        .build()
    }
  }

  @Suppress("UNUSED_PARAMETER")
  private fun liveTranscode(request: RecordedRequest): MockResponse =
    MockResponse.Builder()
      .code(200)
      .addHeader("Content-Type", "audio/mpeg")
      .addHeader("Accept-Ranges", "none")
      .chunkedBody(Buffer().write(transcode), 4_096)
      .build()

  @Suppress("UNUSED_PARAMETER")
  private fun errorPage(request: RecordedRequest): MockResponse =
    MockResponse.Builder()
      .code(200)
      .addHeader("Content-Type", "application/json")
      .body("""{"subsonic-response":{"status":"failed","error":{"code":0,"message":"no"}}}""")
      .build()

  /** How much a skipped play left behind, once its connection has closed and written it down. */
  private fun awaitBytesOfTheSkippedPlay(): Long {
    val deadline = SystemClock.elapsedRealtime() + 10_000
    var kept = 0L
    while (kept == 0L && SystemClock.elapsedRealtime() < deadline) {
      SystemClock.sleep(20)
      kept = cache.getCachedBytes(KEY, 0, audio.size.toLong())
    }
    assertThat(kept).describedAs("bytes kept from the skipped play").isBetween(1L, audio.size - 1L)
    return kept
  }

  /** One play: a fresh player over the shared cache, as after an app restart. */
  private fun play(key: String = KEY, listen: PlayerHarness.() -> Unit) {
    val harness = player()
    try {
      harness.onMain { start(harness, key) }
      harness.listen()
    } finally {
      harness.release()
    }
  }

  private fun start(harness: PlayerHarness, key: String) {
    harness.player.setMediaItem(
      MediaItem.Builder()
        .setUri(server.url("/rest/stream?id=$KEY").toString())
        .setCustomCacheKey(key)
        .build(),
    )
    harness.player.prepare()
    harness.player.play()
  }

  private fun player(): PlayerHarness {
    val factory = NitroPlayerFactory(
      context = context,
      dataSourceFactory = NitrosonicDataSourceFactory(
        OkHttpClient.Builder().addInterceptor(HalfWayStall { stalls(it) }).build(),
        cache,
      ),
      loadErrorPolicy = NavidromeLoadErrorHandlingPolicy(),
      resumePolicy = NeverResume,
    )
    lateinit var harness: PlayerHarness
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      harness = PlayerHarness(factory.createExoPlayer())
    }
    return harness
  }

  /** The song as the next play would read it, with every request refused. */
  private fun playWithoutNetwork(): ByteArray {
    val noNetwork = Call.Factory { throw IOException("this read must not need the network") }
    val source = NitrosonicDataSourceFactory(noNetwork, cache).create().createDataSource()
    source.open(DataSpec.Builder().setUri("http://unused/".toUri()).setKey(KEY).build())
    return try {
      DataSourceUtil.readToEnd(source)
    } finally {
      source.close()
    }
  }

  private companion object {
    const val KEY = "song-1"
  }
}
