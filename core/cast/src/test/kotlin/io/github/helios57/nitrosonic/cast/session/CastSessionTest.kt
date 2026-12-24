package io.github.helios57.nitrosonic.cast.session

import io.github.helios57.nitrosonic.cast.control.UpnpRenderer
import io.github.helios57.nitrosonic.cast.didl.MimeAgreement
import io.github.helios57.nitrosonic.cast.didl.ServedMedia
import io.github.helios57.nitrosonic.cast.discovery.CastDevice
import io.github.helios57.nitrosonic.cast.discovery.DeviceDescription
import io.github.helios57.nitrosonic.cast.fake.FakeRenderer
import io.github.helios57.nitrosonic.cast.http.CastHttpClient
import io.github.helios57.nitrosonic.cast.net.LocalAddress
import io.github.helios57.nitrosonic.cast.proxy.ByteRange
import io.github.helios57.nitrosonic.cast.proxy.MediaProxyServer
import io.github.helios57.nitrosonic.cast.proxy.ProxyRegistry
import io.github.helios57.nitrosonic.cast.proxy.ProxyUpstream
import io.github.helios57.nitrosonic.cast.proxy.UpstreamBody
import io.github.helios57.nitrosonic.cast.route.CastRouter
import io.github.helios57.nitrosonic.cast.soap.SoapClient
import io.github.helios57.nitrosonic.cast.soap.UpnpError
import io.github.helios57.nitrosonic.model.StreamFormat
import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

/**
 * **A cast session against a real renderer, a real proxy and a real router, over real sockets.**
 *
 * Everything below runs against Task 3's `FakeRenderer` -- an in-process **real** UPnP renderer,
 * strict in the ways a Sonos is strict -- and Task 6's real [MediaProxyServer] on loopback. Nothing
 * here substitutes an [UpnpRenderer] or a [CastRouter], because the questions being asked are all of
 * the form *"what did the speaker actually receive"* and *"what does the session report when the
 * speaker stops answering"*, and neither survives being asked of a stand-in.
 *
 * **The half this class exists for is the second one.** A suite that drives play, pause and seek
 * against a healthy renderer proves the easy third: it is satisfied by a session that would report
 * `PLAYING` forever over a speaker that has lost power. `FakeRenderer.disappear` and
 * `FakeRenderer.disappearFor` are what make the hard third observable -- respectively "the speaker
 * is gone" and "the network dropped a few packets" -- and the two of them together are what fix the
 * threshold at three rather than at one.
 *
 * The poll interval is shortened to [POLL_MS] so that cases needing several poll cycles finish in
 * milliseconds. Everything the interval *means* -- that a position extrapolates between polls,
 * that it stops when the renderer stops -- is asserted through [CastPlayback.positionAtMs], which
 * takes the clock as an argument and needs no wall-clock waiting at all.
 */
class CastSessionTest {

  private val closeables = mutableListOf<Closeable>()
  private val registry = ProxyRegistry()
  private val upstream = ConstantUpstream(CONTENT)
  private val proxy = MediaProxyServer(upstream, registry, InetAddress.getLoopbackAddress())
    .also { closeables += it; it.start() }
  private val http = CastHttpClient()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  private val sessionStates = CopyOnWriteArrayList<CastSessionState>()
  private val snapshots = CopyOnWriteArrayList<CastPlayback>()

  private lateinit var session: CastSession
  private lateinit var fake: FakeRenderer

  @AfterEach
  fun tearDown() {
    scope.cancel()
    closeables.forEach { runCatching { it.close() } }
  }

  // ---- the queue and what reaches the renderer -------------------------------------------------

  @Test
  fun `the queue is what was set and the session reports where it is in it`() {
    val session = session()

    runBlocking { session.setQueue(THREE_TRACKS, startIndex = 1) }

    assertThat(session.playback.queueSize).isEqualTo(3)
    assertThat(session.playback.currentIndex).isEqualTo(1)
    assertThat(session.playback.currentMediaId).isEqualTo("track-2")
  }

  @Test
  fun `a start index past the end of the queue lands on the last item, not off it`() {
    val session = session()

    runBlocking { session.setQueue(THREE_TRACKS, startIndex = 9) }

    assertThat(session.playback.currentIndex).isEqualTo(2)
    assertThat(session.playback.currentMediaId).isEqualTo("track-3")
  }

  @Test
  fun `loading sends the uri and the didl to the renderer, in the order the service declares`() {
    val session = session()

    runBlocking { session.setQueue(THREE_TRACKS) }

    // Read off the renderer's recorded bytes, not off the session.
    val request = fake.soapRequests.last { it.action == "SetAVTransportURI" }
    assertThat(request.arguments!!.map { it.first })
      .containsExactly("InstanceID", "CurrentURI", "CurrentURIMetaData")
    assertThat(request.arguments!![1].second).endsWith(".mp3")
    // Escaped exactly once on the wire: a device that decodes what arrived sees `<DIDL-Lite`, one
    // that was sent a pre-escaped document sees `&lt;DIDL-Lite` and answers 714.
    assertThat(request.arguments!![2].second).startsWith("<DIDL-Lite")
    assertThat(request.arguments!![2].second).contains("track-1")
  }

  @Test
  fun `the renderer really fetched the media, from the proxy rather than from navidrome`() {
    // The discriminating observation. `play()` returning, `playWhenReady == true` and a READY state
    // are all satisfied by a renderer that was told to play and could not.
    val session = session()

    runBlocking { session.setQueue(THREE_TRACKS); session.play() }

    val fetch = fake.awaitMediaRequest(timeoutMs = AWAIT_MS)
    assertThat(fetch).isNotNull
    assertThat(fetch!!.target).endsWith(".mp3")
    awaitCondition("the proxy saw a HEAD and a GET") {
      proxy.requestLog.map { it.method }.containsAll(listOf("HEAD", "GET"))
    }
    // ...and the URL it fetched is this phone's, not the credential-bearing upstream.
    assertThat(fetch.target).startsWith(ProxyRegistry.PATH_PREFIX)
  }

  @Test
  fun `the three statements of the served format agree on the wire`() {
    // `MimeAgreement` re-derives all three legs from the artifacts the three parties really see.
    // Both inputs here are BYTES OBSERVED rather than expressions in the code under test: the DIDL
    // document as the renderer received and decoded it, and the `Content-Type` the proxy actually
    // put on the wire. That is why this discriminates where a runtime check inside `CastSession`
    // could not -- see `CastSession.send`'s KDoc.
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }

    val request = fake.soapRequests.last { it.action == "SetAVTransportURI" }
    val documentTheRendererGot = request.arguments!![2].second
    val urlTheRendererGot = request.arguments!![1].second
    val served = http.exchange(URI(urlTheRendererGot), "HEAD")

    assertThat(served.code).isEqualTo(200)
    assertThat(MimeAgreement.disagreements(documentTheRendererGot, served.head.headers["Content-Type"]))
      .isEmpty()
    // ...and the check had something to read on every leg, so "no disagreements" is not "nothing
    // was compared".
    assertThat(served.head.headers["Content-Type"]).isEqualTo("audio/mpeg")
    assertThat(documentTheRendererGot).contains("protocolInfo=\"http-get:*:audio/mpeg:")
    assertThat(MimeAgreement.extensionOfUrl(urlTheRendererGot)).isEqualTo("mp3")
  }

  @Test
  fun `a queue set while paused is not declared unroutable for never having been fetched`() {
    // `CastRouter.confirm` proves a route by waiting for the renderer to FETCH, and a renderer
    // fetches after `Play`. `SimpleBasePlayer` sets the queue before it sets playWhenReady, so
    // proving at load time would sit out the whole proof timeout and then call a perfectly good
    // speaker unroutable. Two observations: nothing failed, and no time was spent waiting.
    val session = session()

    val elapsed = kotlin.system.measureTimeMillis { runBlocking { session.setQueue(THREE_TRACKS) } }

    assertThat(session.playback.failure).isNull()
    assertThat(elapsed).isLessThan(PROOF_TIMEOUT_MS)
    // ...and the deferred proof really happens: playing it proves the route and it still does not
    // fail, which is what stops "defer" becoming "never check".
    runBlocking { session.play() }
    awaitPlaying()
    assertThat(session.playback.failure).isNull()
    awaitCondition("the proxy answered it") { proxy.requestLog.isNotEmpty() }
  }

  // ---- the clock -------------------------------------------------------------------------------

  @Test
  fun `the position advances while the renderer is playing`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    val before = session.playback.positionMs

    fake.advance(2_000L)

    awaitCondition("the poll picked up the renderer's new position") {
      session.playback.positionMs >= before + 2_000L
    }
    assertThat(session.playback.positionMs).isGreaterThan(before)
    assertThat(session.playback.positionAdvancing).isTrue()
  }

  @Test
  fun `the position extrapolates between polls`() {
    // Without this the seek bar ticks once a second, and a progress writer records a position up to
    // a whole poll interval stale. Asked of the snapshot at two clock readings, so it is the
    // extrapolation under test and not the passage of real time.
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()

    val snapshot = session.playback
    val measured = snapshot.positionMeasuredAtMs

    assertThat(snapshot.positionAtMs(measured + POLL_MS / 3))
      .isEqualTo(snapshot.positionMs + POLL_MS / 3)
    assertThat(snapshot.positionAtMs(measured + POLL_MS / 3))
      .isGreaterThan(snapshot.positionAtMs(measured))
  }

  @Test
  fun `pausing stops the clock and reaches the renderer`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()

    runBlocking { session.pause() }

    awaitCondition("the renderer was paused") { fake.currentTransportState() == "PAUSED_PLAYBACK" }
    // The clock stopped, which "Pause was sent" does not prove: a snapshot read an hour later still
    // reports the same position.
    val paused = session.playback
    assertThat(paused.positionAdvancing).isFalse()
    assertThat(paused.positionAtMs(paused.positionMeasuredAtMs + 3_600_000L))
      .isEqualTo(paused.positionMs)
  }

  @Test
  fun `seeking moves the renderer and then the session`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()

    runBlocking { session.seekTo(0, 83_000L) }

    assertThat(fake.soapRequests.last { it.action == "Seek" }.arguments)
      .contains("Unit" to "REL_TIME", "Target" to "0:01:23")
    awaitCondition("the renderer reported the sought position") {
      session.playback.positionMs >= 83_000L
    }
  }

  @Test
  fun `a device that cannot seek by time does not report that it can, and one that can does`() {
    // The honest UI. Task 9 withholds `COMMAND_SEEK_*` on this flag, so a device whose SCPD offers
    // no time seek mode shows no seek bar -- rather than one that answers 710 to every drag.
    val restricted = session(FakeRenderer.Strictness(supportedSeekModes = listOf("TRACK_NR")))
    runBlocking { restricted.setQueue(THREE_TRACKS) }
    assertThat(restricted.playback.canSeek).isFalse()

    // ...and an ordinary device does, so the flag is not simply always off. A second renderer on a
    // second socket, differing from the first in exactly the declared seek mode.
    val ordinary = session()
    runBlocking { ordinary.setQueue(THREE_TRACKS) }
    assertThat(ordinary.playback.canSeek).isTrue()
  }

  // ---- the end of a track, and something that only looks like it --------------------------------

  @Test
  fun `the track ends and the next one is sent to the renderer`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()

    fake.advance(TRACK_MS)
    hardwareStop()

    awaitCondition("a second SetAVTransportURI reached the renderer") {
      fake.soapRequests.count { it.action == "SetAVTransportURI" } >= 2
    }
    val uris = fake.soapRequests.filter { it.action == "SetAVTransportURI" }.map { it.arguments!![1].second }
    assertThat(uris[0]).isNotEqualTo(uris[1])
    assertThat(session.playback.currentIndex).isEqualTo(1)
    assertThat(session.playback.currentMediaId).isEqualTo("track-2")
  }

  @Test
  fun `a stop that is not the end of the track does not skip to the next one`() {
    // The other side of the same branch, with the SAME stimulus: a renderer reports STOPPED both
    // for "finished" and for "somebody pressed stop on the speaker", and the only thing that tells
    // them apart is whether the position reached the duration. Reading them the same way skips a
    // track every time a listener touches the hardware.
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()

    fake.advance(1_000L)
    hardwareStop()

    awaitCondition("the session saw the stop") { !session.playback.positionAdvancing }
    Thread.sleep(POLL_MS * 4)
    assertThat(session.playback.currentIndex).isZero()
    assertThat(fake.soapRequests.count { it.action == "SetAVTransportURI" }).isEqualTo(1)
  }

  @Test
  fun `the end of the last track ends the queue rather than looking for another one`() {
    val session = session()
    runBlocking { session.setQueue(listOf(THREE_TRACKS.last())); session.play() }
    awaitPlaying()

    fake.advance(TRACK_MS)
    hardwareStop()

    awaitCondition("the queue ended") { session.playback.playbackState == CastPlaybackState.ENDED }
    assertThat(session.playback.playWhenReady).isFalse()
    assertThat(fake.soapRequests.count { it.action == "SetAVTransportURI" }).isEqualTo(1)
  }

  /**
   * **"After one song it stops."** Every shape a renderer's end of track comes in.
   *
   * The first shape is the only one the session used to survive: the end was decided from the
   * position read *after* the stop, and a renderer that has stopped usually says `0:00:00`.
   */
  @ParameterizedTest
  @EnumSource(FakeRenderer.EndOfTrack::class)
  fun `the queue goes on after a track ends, whatever the renderer reports once it has`(
    ending: FakeRenderer.EndOfTrack,
  ) {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    fake.advance(TRACK_MS - 1_000L)
    awaitCondition("the last seconds were heard") { session.playback.positionMs >= TRACK_MS - 1_000L }

    fake.finishTrack(ending)
    awaitCondition("the second track plays") {
      session.playback.currentIndex == 1 && session.playback.positionAdvancing
    }
    fake.advance(TRACK_MS - 1_000L)
    awaitCondition("the last seconds were heard") { session.playback.positionMs >= TRACK_MS - 1_000L }
    fake.finishTrack(ending)
    awaitCondition("the third track plays") {
      session.playback.currentIndex == 2 && session.playback.positionAdvancing
    }

    assertThat(session.playback.failure).isNull()
    // Never IDLE between two tracks: Media3 drops the foreground service of an idle player, and an
    // app in the background is not allowed to start it again.
    val afterStart = snapshots.dropWhile { it.playbackState != CastPlaybackState.READY }
    assertThat(afterStart.map { it.playbackState }).doesNotContain(CastPlaybackState.IDLE)
  }

  @Test
  fun `a track that ends while the renderer is between states still ends`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    fake.advance(TRACK_MS - 1_000L)
    awaitCondition("the last seconds were heard") { session.playback.positionMs >= TRACK_MS - 1_000L }

    fake.transitionTo("TRANSITIONING")
    awaitCondition("the session saw it") { !session.playback.positionAdvancing }
    fake.finishTrack(FakeRenderer.EndOfTrack.REWINDS)

    awaitCondition("the second track") { session.playback.currentIndex == 1 }
  }

  @Test
  fun `a track that ends a few seconds before its declared length still ends`() {
    // Libraries round durations and estimate them for VBR files, so the last position heard can be
    // seconds short of the declared end.
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    fake.advance(TRACK_MS - 4_000L)
    awaitCondition("the last seconds were heard") { session.playback.positionMs >= TRACK_MS - 4_000L }

    fake.finishTrack(FakeRenderer.EndOfTrack.REWINDS)

    awaitCondition("the second track") { session.playback.currentIndex == 1 }
  }

  @Test
  fun `stopping the speaker by hand is not the end of the track, even when it forgets the position`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    fake.advance(60_000L)
    awaitCondition("a minute was heard") { session.playback.positionMs >= 60_000L }

    fake.finishTrack(FakeRenderer.EndOfTrack.FORGETS_TRACK)

    awaitCondition("the session reads as paused") { !session.playback.playWhenReady }
    assertThat(session.playback.currentIndex).isZero()
    assertThat(fake.soapRequests.count { it.action == "SetAVTransportURI" }).isEqualTo(1)
    // ...at the minute it reached, not at the zero the renderer answers once it has stopped.
    assertThat(session.playback.positionMs).isGreaterThanOrEqualTo(60_000L)
    assertThat(session.playback.durationMs).isEqualTo(TRACK_MS)
  }

  @Test
  fun `play after the speaker was stopped by hand picks the track up where it was`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    fake.advance(60_000L)
    awaitCondition("a minute was heard") { session.playback.positionMs >= 60_000L }
    fake.finishTrack(FakeRenderer.EndOfTrack.FORGETS_TRACK)
    awaitCondition("the session reads as paused") { !session.playback.playWhenReady }

    runBlocking { session.play() }

    awaitPlaying()
    assertThat(session.playback.currentIndex).isZero()
    assertThat(session.playback.positionMs).isGreaterThanOrEqualTo(60_000L)
    assertThat(fake.soapRequests.last { it.action == "Seek" }.arguments!!.last().second).isEqualTo("0:01:00")
  }

  @Test
  fun `pausing and resuming on the speaker itself is followed`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()

    fake.transitionTo("PAUSED_PLAYBACK")
    awaitCondition("the app shows paused") { !session.playback.playWhenReady }
    fake.transitionTo("PLAYING")
    awaitCondition("the app shows playing") { session.playback.playWhenReady }

    assertThat(session.playback.currentIndex).isZero()
  }

  @Test
  fun `a packet lost at the track change is tried again instead of ending the music`() =
    listOf("SetAVTransportURI", "Play").forEach { lost -> loseAtTheTrackChange(lost) }

  private fun loseAtTheTrackChange(lost: String) {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    fake.advance(TRACK_MS - 1_000L)
    awaitCondition("the last seconds were heard") { session.playback.positionMs >= TRACK_MS - 1_000L }

    fake.loseNext(lost)
    fake.finishTrack(FakeRenderer.EndOfTrack.REWINDS)

    awaitCondition("the second track plays after a lost $lost") {
      session.playback.currentIndex == 1 && session.playback.positionAdvancing
    }
    assertThat(fake.hasLostRequest).describedAs("a $lost was lost at all").isTrue
    // Asking for `Play` alone would start what the speaker still holds, under the next one's name.
    assertThat(fake.currentTrackMetadata()).contains("Track 2")
    assertThat(session.playback.failure).isNull()
    runBlocking { session.release() }
  }

  @Test
  fun `a renderer that is not ready for Play yet is asked again`() {
    // 701 right after `SetAVTransportURI` is a renderer still opening the stream.
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    fake.refuseNext("Play", count = 2, errorCode = UpnpError.TRANSITION_NOT_AVAILABLE)

    runBlocking { session.seekTo(1, 0L) }

    awaitCondition("the second track plays") { session.playback.positionAdvancing }
    assertThat(session.playback.failure).isNull()
    assertThat(session.playback.currentIndex).isEqualTo(1)
  }

  @Test
  fun `a renderer that accepts Play and does nothing is asked again`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS) }
    fake.swallowNextPlay()

    runBlocking { session.play() }

    awaitPlaying()
    assertThat(fake.soapRequests.count { it.action == "Play" }).isEqualTo(2)
  }

  @Test
  fun `a renderer that is never ready to play is reported with what it said last`() {
    val session = session()
    fake.refuseNext("Play", count = 100, errorCode = UpnpError.TRANSITION_NOT_AVAILABLE)

    runBlocking { session.setQueue(THREE_TRACKS); session.play() }

    assertThat(session.playback.failure!!.kind).isEqualTo(CastFailureKind.RENDERER_REFUSED)
    assertThat(session.playback.failure!!.message).contains("Fake Speaker").contains("701")
  }

  @Test
  fun `a renderer that refuses to play for another reason is not asked again`() {
    val session = session()
    fake.refuseNext("Play", count = 100, errorCode = UpnpError.ACTION_FAILED)

    runBlocking { session.setQueue(THREE_TRACKS); session.play() }

    assertThat(session.playback.failure!!.kind).isEqualTo(CastFailureKind.RENDERER_REFUSED)
    assertThat(fake.soapRequests.count { it.action == "Play" }).isEqualTo(1)
  }

  @Test
  fun `a renderer that is asked again and refuses is asked once more`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS) }
    fake.swallowNextPlay()
    runBlocking { session.play() }
    fake.refuseNext("Play", count = 1, errorCode = UpnpError.TRANSITION_NOT_AVAILABLE)

    awaitPlaying()

    assertThat(fake.soapRequests.count { it.action == "Play" }).isEqualTo(3)
    assertThat(session.playback.failure).isNull()
  }

  @Test
  fun `a resume position refused while the renderer is still loading is asked for again`() {
    // For a book this is the difference between chapter nine and the title page. It used to be
    // worse than that: the refusal ended the session.
    val session = session()
    fake.refuseNext("Seek", count = 1, errorCode = UpnpError.TRANSITION_NOT_AVAILABLE)

    runBlocking { session.setQueue(THREE_TRACKS, startPositionMs = 90_000L); session.play() }

    awaitPlaying()
    awaitCondition("the renderer is at the resume position") { session.playback.positionMs >= 90_000L }
    awaitCondition("the seek was repeated") { fake.soapRequests.count { it.action == "Seek" } == 2 }
    assertThat(session.playback.failure).isNull()
  }

  @Test
  fun `a renderer that starts at zero after accepting a resume position is asked for it again`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS, startPositionMs = 90_000L) }
    fake.rewind()

    runBlocking { session.play() }

    awaitCondition("the seek was repeated") { fake.soapRequests.count { it.action == "Seek" } == 2 }
    awaitCondition("the session reports it") {
      session.playback.positionAdvancing && session.playback.positionMs >= 90_000L
    }
  }

  @Test
  fun `a seek refused while playing does not end the session`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    fake.refuseNext("Seek", count = 1, errorCode = UpnpError.TRANSITION_NOT_AVAILABLE)

    runBlocking { session.seekTo(0, 83_000L) }

    awaitCondition("the seek went through") { session.playback.positionMs >= 83_000L && session.playback.positionAdvancing }
    assertThat(session.playback.failure).isNull()
  }

  @Test
  fun `a renderer that cannot pause is stopped, and play picks the track up again`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    fake.advance(60_000L)
    awaitCondition("a minute was heard") { session.playback.positionMs >= 60_000L }
    fake.refuseNext("Pause", count = 1, errorCode = UpnpError.TRANSITION_NOT_AVAILABLE)

    runBlocking { session.pause() }

    assertThat(session.playback.failure).isNull()
    assertThat(fake.currentTransportState()).isEqualTo("STOPPED")
    runBlocking { session.play() }
    awaitPlaying()
    assertThat(session.playback.positionMs).isGreaterThanOrEqualTo(60_000L)
  }

  @Test
  fun `a speaker whose volume cannot be changed goes on playing`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    val before = session.playback.volumePercent
    fake.refuseNext("SetVolume", count = 1, errorCode = UpnpError.ACTION_FAILED)

    runBlocking { session.setVolumePercent(before + 20) }

    assertThat(session.playback.failure).isNull()
    // The slider shows what the speaker does, not what was asked of it.
    assertThat(session.playback.volumePercent).isEqualTo(before)
  }

  @Test
  fun `a speaker that will not say how loud it is plays all the same`() {
    val session = session()
    fake.refuseNext("GetVolume", count = 1, errorCode = UpnpError.ACTION_FAILED)

    runBlocking { session.setQueue(THREE_TRACKS); session.play() }

    awaitPlaying()
    assertThat(session.playback.failure).isNull()
    assertThat(session.playback.volumePercent).isEqualTo(CastSession.DEFAULT_VOLUME_PERCENT)
  }

  @Test
  fun `a renderer that takes a new track only when stopped is stopped first`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    fake.refuseNext("SetAVTransportURI", count = 1, errorCode = UpnpError.TRANSPORT_IS_LOCKED)

    runBlocking { session.seekTo(1, 0L) }

    assertThat(session.playback.failure).isNull()
    assertThat(fake.soapRequests.count { it.action == "Stop" }).isEqualTo(1)
    awaitCondition("the second track plays") { session.playback.positionAdvancing }
  }

  @Test
  fun `play after the queue has ended starts the last track again`() {
    val session = session()
    runBlocking { session.setQueue(listOf(THREE_TRACKS.last())); session.play() }
    awaitPlaying()
    fake.advance(TRACK_MS - 1_000L)
    awaitCondition("the last seconds were heard") { session.playback.positionMs >= TRACK_MS - 1_000L }
    fake.finishTrack(FakeRenderer.EndOfTrack.FORGETS_TRACK)
    awaitCondition("the queue ended") { session.playback.playbackState == CastPlaybackState.ENDED }
    // The seek bar stays at the end of what was heard, whatever the renderer has forgotten.
    assertThat(session.playback.positionMs).isEqualTo(TRACK_MS)

    runBlocking { session.play() }

    awaitPlaying()
    assertThat(session.playback.playbackState).isEqualTo(CastPlaybackState.READY)
    assertThat(session.playback.positionMs).isLessThan(TRACK_MS / 2)
  }

  @Test
  fun `dragging back into a track that has ended plays it from there`() {
    val session = session()
    runBlocking { session.setQueue(listOf(THREE_TRACKS.last())); session.play() }
    awaitPlaying()
    fake.advance(TRACK_MS - 1_000L)
    awaitCondition("the last seconds were heard") { session.playback.positionMs >= TRACK_MS - 1_000L }
    fake.finishTrack(FakeRenderer.EndOfTrack.FORGETS_TRACK)
    awaitCondition("the queue ended") { session.playback.playbackState == CastPlaybackState.ENDED }

    runBlocking { session.seekTo(0, TRACK_MS / 2); session.play() }

    awaitPlaying()
    assertThat(session.playback.positionMs).isBetween(TRACK_MS / 2 - 2_000L, TRACK_MS / 2 + 2_000L)
    assertThat(session.playback.durationMs).isEqualTo(TRACK_MS)
  }

  @Test
  fun `a renderer that never starts what it accepted is reported, not waited for forever`() {
    val session = session()
    fake.swallowEveryPlay()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    // While there is hope it is loading, and says so.
    assertThat(session.playback.playbackState).isEqualTo(CastPlaybackState.BUFFERING)

    awaitCondition("the session gave up") { session.playback.failure != null }

    assertThat(session.playback.failure!!.kind).isEqualTo(CastFailureKind.RENDERER_REFUSED)
    assertThat(session.playback.failure!!.message).contains("Fake Speaker").contains("did not start")
  }

  @Test
  fun `a track the speaker refuses in the middle of a queue is skipped, not the end of the queue`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    fake.advance(TRACK_MS - 1_000L)
    awaitCondition("the last seconds were heard") { session.playback.positionMs >= TRACK_MS - 1_000L }
    fake.refuseNext("SetAVTransportURI", count = 1, errorCode = UpnpError.ILLEGAL_MIME_TYPE)

    fake.finishTrack(FakeRenderer.EndOfTrack.REWINDS)

    awaitCondition("the third track plays") {
      session.playback.currentIndex == 2 && session.playback.positionAdvancing
    }
    assertThat(session.playback.failure).isNull()
  }

  @Test
  fun `a track the speaker takes and cannot decode is skipped as well`() {
    // The other way to say no: `200` to the track and to `Play`, and an error in the next poll.
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    fake.advance(TRACK_MS - 1_000L)
    awaitCondition("the last seconds were heard") { session.playback.positionMs >= TRACK_MS - 1_000L }
    fake.failToDecodeNextTrack()

    fake.finishTrack(FakeRenderer.EndOfTrack.REWINDS)

    awaitCondition("the third track plays") {
      session.playback.currentIndex == 2 && session.playback.positionAdvancing
    }
    assertThat(session.playback.failure).isNull()
  }

  @Test
  fun `a queue of which the speaker can play nothing is not raced through to its end`() {
    val session = session()
    val evening = (1..20).map { THREE_TRACKS.first().copy(mediaId = "evening-$it") }
    runBlocking { session.setQueue(evening); session.play() }
    awaitPlaying()
    fake.refuseNext("SetAVTransportURI", count = 100, errorCode = UpnpError.ILLEGAL_MIME_TYPE)

    playToTheEnd(session)

    awaitCondition("the refusals are said") { session.playback.failure != null }
    assertThat(session.playback.failure!!.kind).isEqualTo(CastFailureKind.RENDERER_REFUSED)
    assertThat(session.playback.currentIndex).isLessThan(10)
  }

  @Test
  fun `a last track the speaker refuses is reported`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS.take(2)); session.play() }
    awaitPlaying()
    fake.advance(TRACK_MS - 1_000L)
    awaitCondition("the last seconds were heard") { session.playback.positionMs >= TRACK_MS - 1_000L }
    fake.refuseNext("SetAVTransportURI", count = 1, errorCode = UpnpError.ILLEGAL_MIME_TYPE)

    fake.finishTrack(FakeRenderer.EndOfTrack.REWINDS)

    awaitCondition("the refusal is said") { session.playback.failure != null }
    assertThat(session.playback.failure!!.kind).isEqualTo(CastFailureKind.RENDERER_REFUSED)
  }

  // ---- failures ---------------------------------------------------------------------------------

  @Test
  fun `a renderer reporting ERROR_OCCURRED becomes a reported failure and not a silent stall`() {
    // `CurrentTransportStatus = ERROR_OCCURRED` is how a renderer says it could not play what it
    // was given, and it arrives in a different out-argument from the state -- usually alongside an
    // ordinary STOPPED. Swallowing it produces a track that never starts and never fails.
    val session = session(identity = FakeRenderer.Identity(transportStatus = ERROR_OCCURRED))
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }

    awaitCondition("the session failed") { session.playback.failure != null }
    assertThat(session.playback.failure!!.kind).isEqualTo(CastFailureKind.RENDERER_REFUSED)
    assertThat(session.playback.playbackState).isEqualTo(CastPlaybackState.IDLE)
    assertThat(sessionStates.filterIsInstance<CastSessionState.Failed>()).isNotEmpty
  }

  @Test
  fun `a grouped sonos is reported rather than silently accepted`() {
    // Sonos quirk 4: a follower accepts `SetAVTransportURI` and plays nothing. The session must say
    // so, because "playing on Kitchen" over silence is the worst possible report.
    val session = session(identity = FakeRenderer.Identity(followingCoordinator = "x-rincon:RINCON_OTHER"))

    runBlocking { session.setQueue(THREE_TRACKS) }

    assertThat(session.playback.failure!!.kind).isEqualTo(CastFailureKind.RENDERER_REFUSED)
    assertThat(session.playback.failure!!.message).contains("Ungroup it")
    assertThat(session.playback.failure!!.message).contains("x-rincon:RINCON_OTHER")
    assertThat(session.playback.playbackState).isEqualTo(CastPlaybackState.IDLE)
  }

  @Test
  fun `a failed session ignores later commands rather than replacing the diagnosis with its symptoms`() {
    // Measured, not imagined: this is why the assertion above is about the FIRST failure. The
    // grouped speaker refuses `SetAVTransportURI`, so nothing is loaded, so the `Play` that follows
    // refuses too -- with `701 Transition not available`, which is the consequence of the real
    // problem and tells a user nothing. Without the refusal it is what they would have been shown.
    val session = session(identity = FakeRenderer.Identity(followingCoordinator = "x-rincon:RINCON_OTHER"))
    runBlocking { session.setQueue(THREE_TRACKS) }
    val diagnosis = session.playback.failure!!
    val asked = fake.soapRequests.size

    runBlocking { session.play(); session.seekTo(0, 1_000L); session.stop() }

    assertThat(session.playback.failure).isEqualTo(diagnosis)
    assertThat(diagnosis.message).doesNotContain("701")
    // ...and the refusal really refused: nothing further reached the speaker. Not even the track
    // again, which this one would refuse with the very same words.
    assertThat(fake.soapRequests).hasSize(asked)
  }

  @Test
  fun `a device this phone has no route to fails the session with a reason, and publishes nothing`() {
    val session = session(router = router(localAddress = { null }))

    runBlocking { session.setQueue(THREE_TRACKS) }

    assertThat(session.playback.failure!!.kind).isEqualTo(CastFailureKind.UNROUTABLE)
    assertThat(session.playback.failure!!.message).contains("Fake Speaker cannot be reached")
    assertThat(fake.soapRequests.none { it.action == "SetAVTransportURI" }).isTrue()
  }

  // ---- the renderer that disappears mid-stream ---------------------------------------------------

  @Test
  fun `a renderer that disappears mid-stream ends the session with the last known position`() {
    // **The whole point of this class.** Spec section 6 says playback stopping when the speaker
    // goes away is intended behaviour; playback *appearing to continue* is not.
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    fake.advance(42_000L)
    awaitCondition("the renderer reported 42 s") { session.playback.positionMs >= 42_000L }

    fake.disappear()

    awaitCondition("the session was declared lost") {
      sessionStates.any { it is CastSessionState.Lost }
    }
    val lost = sessionStates.filterIsInstance<CastSessionState.Lost>().first()
    assertThat(lost.deviceName).isEqualTo("Fake Speaker")
    assertThat(lost.mediaId).isEqualTo("track-1")
    // The position Task 9 resumes from. Zero here silently sends the listener back to the start of
    // the track -- or, for a book, to the start of the book.
    assertThat(lost.positionMs).isGreaterThanOrEqualTo(42_000L)
    assertThat(session.playback.failure!!.kind).isEqualTo(CastFailureKind.RENDERER_UNREACHABLE)
    assertThat(session.playback.playbackState).isEqualTo(CastPlaybackState.IDLE)
  }

  @Test
  fun `a renderer that disappears mid-stream stops the clock instead of playing on forever`() {
    // The other half, and the one a `Lost` state alone does not give you. A session that reported
    // the loss but left the position extrapolating would show a seek bar running to the end of a
    // track nobody can hear, and would hand a progress writer a position that was never played.
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    fake.advance(42_000L)
    awaitCondition("the renderer reported 42 s") { session.playback.positionMs >= 42_000L }

    fake.disappear()
    awaitCondition("the session was declared lost") {
      sessionStates.any { it is CastSessionState.Lost }
    }

    val frozen = session.playback
    assertThat(frozen.positionAdvancing).isFalse()
    assertThat(frozen.positionAtMs(frozen.positionMeasuredAtMs + 600_000L))
      .isEqualTo(frozen.positionMs)
    // ...and it froze at the last position the renderer really reported, not at zero and not at the
    // end of the track.
    assertThat(frozen.positionMs).isBetween(42_000L, TRACK_MS - 1)
  }

  @Test
  fun `two consecutive missed polls do not end the session, and a good poll resets the count`() {
    // The other direction, and the reason the threshold is three rather than one: a single dropped
    // poll on a busy network is ordinary, and ending a session on it makes casting unusable on real
    // Wi-Fi. Counted in requests by the fake rather than timed, so the assertion is exact rather
    // than a race against the poll loop's phase.
    //
    // **Two, written as a literal**, and this is the whole discrimination. Writing it as
    // `LOST_AFTER_FAILURES - 1` was measured to make this test blind to the mutation it exists to
    // catch: at a threshold of 1 the expression is 0, the fake hangs up on nothing, and the suite
    // stayed green with `LOST_AFTER_FAILURES = 1` in the tree (probe
    // `session/lost-after-one-failure`, MISSED). A test parameterised by the constant under test
    // moves with it and can never fail. This asserts a fact about the product instead: two missed
    // polls in a row are survivable.
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()

    // Twice, with successful polls in between: 4 failed polls in total, never 3 in a row. A
    // hung-up request is never recorded, so a growing count of recorded polls is proof that the
    // hang-ups were consumed AND that the renderer is being talked to again.
    repeat(2) {
      val before = pollCount()
      fake.disappearFor(2)
      awaitCondition("the polls resumed after two hang-ups") { pollCount() >= before + 2 }
    }

    assertThat(sessionStates.filterIsInstance<CastSessionState.Lost>()).isEmpty()
    assertThat(session.playback.failure).isNull()
    assertThat(session.playback.playbackState).isEqualTo(CastPlaybackState.READY)
  }

  @Test
  fun `a upnp error from a poll is not mistaken for a dead speaker`() {
    // Task 5 keeps `UpnpErrorException` and `SoapTransportException` apart so this branch can. The
    // speaker answered -- it is there -- and folding the two together would let one 501 on some
    // firmware tear down every session three seconds in.
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()

    val before = pollCount()
    // Five, as a literal and not as `LOST_AFTER_FAILURES + 2`, for the reason written out in
    // `two consecutive missed polls...`: an expression over the constant under test moves with it.
    // Five refusals in a row is comfortably more than any threshold a renderer should be declared
    // dead at, which is the fact being asserted.
    fake.faultNextControlRequests(5, UpnpError.ACTION_FAILED)

    // A faulted request IS recorded, so this waits out all five refusals and two good polls after.
    awaitCondition("the renderer refused five polls and then answered again") {
      pollCount() >= before + 7
    }
    assertThat(sessionStates.filterIsInstance<CastSessionState.Lost>()).isEmpty()
    assertThat(session.playback.failure).isNull()
  }

  @Test
  fun `stopping reaches the renderer and stops the clock`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()

    runBlocking { session.stop() }

    awaitCondition("the renderer stopped") { fake.currentTransportState() == "STOPPED" }
    val stopped = session.playback
    assertThat(stopped.positionAdvancing).isFalse()
    assertThat(stopped.playWhenReady).isFalse()
    // Stopped with a queue is still READY -- the item is loaded and playable. IDLE here would tell
    // a UI there is nothing to press play on.
    assertThat(stopped.playbackState).isEqualTo(CastPlaybackState.READY)
  }

  @Test
  fun `an empty queue loads nothing, and play waits for something to play`() {
    // A speaker chosen before any music is. Sending `Play` to a renderer with nothing in it is
    // answered 701, and that used to end the cast before the first track was picked.
    val session = session()

    runBlocking { session.setQueue(emptyList()); session.play() }

    assertThat(session.playback.playbackState).isEqualTo(CastPlaybackState.IDLE)
    assertThat(session.playback.failure).isNull()
    assertThat(fake.soapRequests.none { it.action in setOf("SetAVTransportURI", "Play") }).isTrue()

    runBlocking { session.setQueue(THREE_TRACKS) }

    awaitPlaying()
  }

  // ---- editing the queue -------------------------------------------------------------------------

  @Test
  fun `adding, moving and removing other tracks does not disturb the one playing`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS, startIndex = 1); session.play() }
    awaitPlaying()
    val (first, second, third) = THREE_TRACKS
    val added = first.copy(mediaId = "track-4")

    runBlocking { session.editQueue(listOf(third, first, second, added), cameFrom = listOf(2, 0, 1, NEW)) }

    assertThat(session.playback.currentIndex).isEqualTo(2)
    assertThat(session.playback.queueSize).isEqualTo(4)
    runBlocking { session.editQueue(listOf(second, added), cameFrom = listOf(2, 3)) }

    assertThat(session.playback.currentIndex).isEqualTo(0)
    assertThat(session.playback.currentMediaId).isEqualTo("track-2")
    assertThat(session.playback.positionAdvancing).isTrue()
    assertThat(sentToRenderer()).isEqualTo(1)
  }

  @Test
  fun `a track added while the last one plays is what comes next`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS.take(1)); session.play() }
    awaitPlaying()

    runBlocking { session.editQueue(THREE_TRACKS.take(2), cameFrom = listOf(0, NEW)) }
    playToTheEnd(session)

    awaitCondition("the added track plays") {
      session.playback.currentMediaId == "track-2" && session.playback.positionAdvancing
    }
  }

  @Test
  fun `removing the track that is playing goes on with the one after it`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()

    runBlocking { session.editQueue(THREE_TRACKS.drop(1), cameFrom = listOf(1, 2)) }

    awaitCondition("the next track plays") {
      session.playback.currentMediaId == "track-2" && session.playback.positionAdvancing
    }
    assertThat(session.playback.currentIndex).isEqualTo(0)
  }

  @Test
  fun `removing the last track while it plays ends the queue and stops the speaker`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS, startIndex = 2); session.play() }
    awaitPlaying()

    runBlocking { session.editQueue(THREE_TRACKS.take(2), cameFrom = listOf(0, 1)) }

    assertThat(session.playback.playbackState).isEqualTo(CastPlaybackState.ENDED)
    assertThat(session.playback.currentIndex).isEqualTo(1)
    assertThat(fake.currentTransportState()).isEqualTo("STOPPED")
  }

  @Test
  fun `clearing the queue stops the speaker and leaves the session usable`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()

    runBlocking { session.editQueue(emptyList(), cameFrom = emptyList()) }

    assertThat(session.playback.playbackState).isEqualTo(CastPlaybackState.IDLE)
    assertThat(session.playback.failure).isNull()
    assertThat(fake.currentTransportState()).isEqualTo("STOPPED")

    // And the first thing added to an empty queue is loaded, like on the phone.
    runBlocking { session.editQueue(THREE_TRACKS.take(1), cameFrom = listOf(NEW)); session.play() }

    awaitPlaying()
    assertThat(session.playback.currentMediaId).isEqualTo("track-1")
  }

  @Test
  fun `clearing the queue of a speaker that refuses to stop leaves the session usable`() {
    // 701 to a `Stop` is a renderer that has stopped already, and that is no reason to give it up.
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    fake.refuseNext("Stop", count = 1, errorCode = UpnpError.TRANSITION_NOT_AVAILABLE)

    runBlocking { session.editQueue(emptyList(), cameFrom = emptyList()) }

    assertThat(session.playback.failure).isNull()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
  }

  @Test
  fun `editing the queue of a failed session sends nothing to the speaker`() {
    // The queue is still shown and can still be edited. The speaker is not to be asked again.
    val session = session(identity = FakeRenderer.Identity(followingCoordinator = "x-rincon:RINCON_OTHER"))
    runBlocking { session.setQueue(THREE_TRACKS) }
    val diagnosis = session.playback.failure!!
    val asked = fake.soapRequests.size

    runBlocking { session.editQueue(THREE_TRACKS.drop(1), cameFrom = listOf(1, 2)) }
    runBlocking { session.editQueue(emptyList(), cameFrom = emptyList()) }

    assertThat(session.playback.failure).isEqualTo(diagnosis)
    assertThat(fake.soapRequests).hasSize(asked)
  }

  @Test
  fun `clearing the queue after a track the speaker could not play sends nothing to it`() {
    // Unlike the one above, this speaker had taken the track. There is something to stop, but nobody
    // to ask: the session is over and the next one may already be talking to the same speaker.
    val session = session(identity = FakeRenderer.Identity(transportStatus = ERROR_OCCURRED))
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitCondition("the session failed") { session.playback.failure != null }

    runBlocking { session.editQueue(emptyList(), cameFrom = emptyList()) }

    assertThat(fake.soapRequests.map { it.action }).contains("Play").doesNotContain("Stop")
  }

  @Test
  fun `a command that cannot reach the renderer counts toward losing it, exactly as a poll does`() {
    // A command failing and a poll failing must agree about when a speaker has gone -- otherwise a
    // session with no poll running (nothing loaded yet) can never be declared lost at all, and sits
    // accepting commands into a void.
    val session = session()
    fake.disappear()

    runBlocking { repeat(CastSession.LOST_AFTER_FAILURES - 1) { session.setVolumePercent(40 + it) } }
    assertThat(sessionStates.filterIsInstance<CastSessionState.Lost>()).isEmpty()
    assertThat(session.playback.failure).isNull()

    runBlocking { session.setVolumePercent(43) }

    val lost = sessionStates.filterIsInstance<CastSessionState.Lost>().single()
    assertThat(session.playback.failure!!.kind).isEqualTo(CastFailureKind.RENDERER_UNREACHABLE)
    // Nothing was queued, so there is no track to resume and this says so rather than inventing one.
    assertThat(lost.mediaId).isNull()
    assertThat(lost.positionMs).isZero()
  }

  @Test
  fun `a renderer that never fetches falls back to fetching for itself, when that is switched on`() {
    // Task 7's fallback, end to end. The renderer is told to play and does not fetch, so the proof
    // times out and the item is re-issued against the upstream URL.
    val session = session(router = router(allowRendererDirect = true, proofTimeoutMs = SHORT_PROOF_MS))
    fake.fetchesMedia = false

    runBlocking { session.setQueue(listOf(EXTENSIONED_UPSTREAM)); session.play() }

    val uris = fake.soapRequests.filter { it.action == "SetAVTransportURI" }.map { it.arguments!![1].second }
    assertThat(uris).hasSize(2)
    assertThat(uris[0]).startsWith("http://127.0.0.1:${proxy.port}${ProxyRegistry.PATH_PREFIX}")
    assertThat(uris[1]).isEqualTo(EXTENSIONED_UPSTREAM.upstreamUrl)
    assertThat(session.playback.failure).isNull()
  }

  @Test
  fun `a renderer-direct fallback to a real subsonic url is refused by a strict renderer, and said so`() {
    // Task 7 measured this and could not fix it: a Subsonic stream URL's PATH carries no file
    // extension, Sonos infers the MIME type from the URL, and a strict renderer answers 714. What
    // this task owns is that the refusal becomes a reported failure rather than silence -- and that
    // the message does not carry the URL, which for this route is the credential-bearing one.
    val session = session(router = router(allowRendererDirect = true, proofTimeoutMs = SHORT_PROOF_MS))
    fake.fetchesMedia = false

    runBlocking { session.setQueue(listOf(THREE_TRACKS.first())); session.play() }

    assertThat(session.playback.failure!!.kind).isEqualTo(CastFailureKind.RENDERER_REFUSED)
    assertThat(session.playback.failure!!.message).contains("714")
    assertThat(session.playback.failure!!.message).doesNotContain("nav.example")
    assertThat(session.playback.playbackState).isEqualTo(CastPlaybackState.IDLE)
  }

  @Test
  fun `a renderer that never fetches and cannot fetch for itself fails with a reason a user can act on`() {
    // The outcome that matters most in this whole subsystem: without it the tap is accepted, `Play`
    // answers 200, the UI says "Playing on Kitchen", and nothing comes out of the speaker, forever.
    val session = session(router = router(allowRendererDirect = false, proofTimeoutMs = SHORT_PROOF_MS))
    fake.fetchesMedia = false

    runBlocking { session.setQueue(THREE_TRACKS); session.play() }

    assertThat(session.playback.failure!!.kind).isEqualTo(CastFailureKind.UNROUTABLE)
    assertThat(session.playback.failure!!.message).contains("Fake Speaker did not fetch anything")
    assertThat(session.playback.playbackState).isEqualTo(CastPlaybackState.IDLE)
  }

  @Test
  fun `seeking to another track re-issues the uri rather than sending a seek into thin air`() {
    // A renderer's transport knows about one URI at a time, so a cross-track seek is a load and not
    // a `Seek` -- and the new track needs its own route and its own DIDL anyway.
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()

    runBlocking { session.seekTo(2, 5_000L) }

    awaitCondition("the third track was sent") {
      fake.soapRequests.count { it.action == "SetAVTransportURI" } == 2
    }
    val uris = fake.soapRequests.filter { it.action == "SetAVTransportURI" }.map { it.arguments!![1].second }
    assertThat(uris[0]).isNotEqualTo(uris[1])
    assertThat(session.playback.currentIndex).isEqualTo(2)
    assertThat(session.playback.currentMediaId).isEqualTo("track-3")
    assertThat(fake.soapRequests.last { it.action == "Seek" }.arguments)
      .contains("Target" to "0:00:05")
  }

  @Test
  fun `a released session accepts nothing further, including a second release`() {
    val session = session()
    runBlocking { session.release() }
    val stops = fake.soapRequests.count { it.action == "Stop" }

    runBlocking {
      session.setQueue(THREE_TRACKS)
      session.play()
      session.stop()
      session.seekTo(0, 1_000L)
      session.setVolumePercent(80)
      session.release()
    }

    assertThat(session.playback.queueSize).isZero()
    assertThat(fake.soapRequests.none { it.action == "SetAVTransportURI" }).isTrue()
    // A second release must not send a second Stop, or revoke tokens a later session published.
    assertThat(fake.soapRequests.count { it.action == "Stop" }).isEqualTo(stops)
    assertThat(session.sessionState).isEqualTo(CastSessionState.Idle)
  }

  @Test
  fun `a renderer that reports no position keeps the last one instead of resetting to the start`() {
    // `RelTime = NOT_IMPLEMENTED` is a real answer from real firmware, and `UpnpTime.parseClock`
    // returns `null` for it rather than `0` precisely so this arm can exist. Read as zero it would
    // snap the seek bar back to the start once a second, and write a resume position of 0 for a
    // book somebody was forty minutes into.
    val session = session(identity = FakeRenderer.Identity(reportsPosition = false))
    runBlocking { session.setQueue(THREE_TRACKS, startPositionMs = 90_000L); session.play() }
    awaitPlaying()

    awaitCondition("several polls have happened") { pollCount() >= 3 }

    assertThat(session.playback.positionMs).isEqualTo(90_000L)
    // ...and the duration is the one the library knew, not the NOT_IMPLEMENTED the device sent.
    assertThat(session.playback.durationMs).isEqualTo(TRACK_MS)
    // ...and the bar still moves, by extrapolating from what was last known.
    val snapshot = session.playback
    assertThat(snapshot.positionAtMs(snapshot.positionMeasuredAtMs + 2_000L)).isEqualTo(92_000L)
  }

  @Test
  fun `the queue goes on after a track ends on a renderer that always says it is at zero`() {
    val short = THREE_TRACKS.map { it.copy(durationMs = SHORT_TRACK_MS) }
    val session = session(identity = FakeRenderer.Identity(positionStuckAtZero = true))
    runBlocking { session.setQueue(short); session.play() }
    awaitPlaying()

    awaitCondition("the track's length went by") {
      session.playback.positionAtMs(System.currentTimeMillis()) >= SHORT_TRACK_MS
    }
    fake.finishTrack(FakeRenderer.EndOfTrack.REWINDS)

    awaitCondition("the next track was sent") { session.playback.currentIndex == 1 }
  }

  @Test
  fun `a renderer that says zero until it has buffered does not lose its real position`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    awaitCondition("several polls said zero") { pollCount() >= 4 }

    fake.advance(20_000L)

    awaitCondition("the real position arrived") { session.playback.positionMs == 20_000L }
  }

  // ---- repeat ------------------------------------------------------------------------------------

  @Test
  fun `repeating the queue goes back to its first track after its last`() {
    val session = session()
    runBlocking { session.setRepeat(CastRepeat.ALL); session.setQueue(THREE_TRACKS, startIndex = 2); session.play() }
    awaitPlaying()

    playToTheEnd(session)

    awaitCondition("the first track was sent") { session.playback.currentIndex == 0 && sentToRenderer() == 2 }
    awaitPlaying()
    assertThat(session.playback.playWhenReady).isTrue()
    assertThat(session.playback.repeat).isEqualTo(CastRepeat.ALL)
  }

  @Test
  fun `repeating a track sends that track again`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS, startIndex = 1); session.setRepeat(CastRepeat.ONE); session.play() }
    awaitPlaying()

    playToTheEnd(session)

    awaitCondition("a track was sent") { sentToRenderer() == 2 }
    awaitPlaying()
    assertThat(session.playback.currentIndex).isEqualTo(1)
    assertThat(session.playback.currentMediaId).isEqualTo("track-2")
  }

  @Test
  fun `a repeated track the speaker cannot play is reported and not tried forever`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.setRepeat(CastRepeat.ONE); session.play() }
    awaitPlaying()

    fake.refuseNext("SetAVTransportURI", count = 10, errorCode = UpnpError.RESOURCE_NOT_FOUND)
    playToTheEnd(session)

    awaitCondition("the session failed") { session.playback.failure != null }
    assertThat(session.playback.currentIndex).isZero()
  }

  @Test
  fun `removing the last track while it plays goes back to the first when the queue repeats`() {
    val session = session()
    runBlocking { session.setRepeat(CastRepeat.ALL); session.setQueue(THREE_TRACKS, startIndex = 2); session.play() }
    awaitPlaying()

    runBlocking { session.editQueue(THREE_TRACKS.take(2), cameFrom = listOf(0, 1)) }

    assertThat(session.playback.currentMediaId).isEqualTo("track-1")
    awaitPlaying()
  }

  // ---- the track after this one --------------------------------------------------------------------

  @Test
  fun `the next track is asked for while the current one plays, so that it is ready`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()

    awaitCondition("the next track was measured") {
      upstream.measured.contains(THREE_TRACKS[1].upstreamUrl)
    }
    assertThat(upstream.measured).doesNotContain(THREE_TRACKS[2].upstreamUrl)
  }

  @Test
  fun `a transport state this client cannot parse is not read as the end of a track`() {
    // `TransportState` keeps `UNKNOWN` apart from `STOPPED` for exactly this: folded together, one
    // unrecognised value from one firmware skips a track every second.
    val session = session(identity = FakeRenderer.Identity(transportStateOverride = "SOMETHING_NEW"))
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }

    awaitCondition("several polls have happened") { pollCount() >= 3 }

    assertThat(session.playback.playbackState).isEqualTo(CastPlaybackState.IDLE)
    assertThat(session.playback.positionAdvancing).isFalse()
    assertThat(session.playback.currentIndex).isZero()
    assertThat(fake.soapRequests.count { it.action == "SetAVTransportURI" }).isEqualTo(1)
  }

  @Test
  fun `a track whose length this app does not know never declares itself finished`() {
    // The other side of the end-of-track test's first condition. With no duration there is nothing
    // to compare a position against, so STOPPED can only mean "somebody stopped it" -- and guessing
    // otherwise would skip the rest of the queue on the first track with no length.
    val session = session()
    runBlocking { session.setQueue(listOf(THREE_TRACKS.first().copy(durationMs = 0L))); session.play() }
    awaitPlaying()

    fake.advance(60_000L)
    hardwareStop()
    awaitCondition("the session saw the stop") { !session.playback.positionAdvancing }
    Thread.sleep(POLL_MS * 4)

    assertThat(session.playback.durationMs).isZero()
    assertThat(session.playback.playbackState).isNotEqualTo(CastPlaybackState.ENDED)
    assertThat(session.playback.currentIndex).isZero()
  }

  @Test
  fun `a device with no volume control reports the default rather than pretending to have read one`() {
    val session = session(identity = FakeRenderer.Identity(hasRenderingControl = false))

    runBlocking { session.setQueue(THREE_TRACKS) }

    assertThat(session.playback.volumePercent).isEqualTo(CastSession.DEFAULT_VOLUME_PERCENT)
    assertThat(fake.soapRequests.none { it.action == "GetVolume" }).isTrue()
  }

  @Test
  fun `a track change whose route cannot be proved fails the session rather than playing silence`() {
    // The route is proved per item, so the second track's proof is a fresh question -- and the
    // answer can differ, because the phone may have changed network between two tracks of an album.
    val session = session(router = router(proofTimeoutMs = SHORT_PROOF_MS))
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()

    fake.fetchesMedia = false
    runBlocking { session.seekTo(1, 0L) }

    assertThat(session.playback.failure!!.kind).isEqualTo(CastFailureKind.UNROUTABLE)
    assertThat(session.playback.playbackState).isEqualTo(CastPlaybackState.IDLE)
  }

  @Test
  fun `playing again once the route is proved does not prove it a second time`() {
    // `unprovedRoute` is cleared by the first Play. A pause and a resume must not sit out another
    // proof timeout -- and must not wait at all when the renderer has already fetched.
    val session = session(router = router(proofTimeoutMs = PROOF_TIMEOUT_MS))
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    runBlocking { session.pause() }
    fake.fetchesMedia = false

    val elapsed = kotlin.system.measureTimeMillis { runBlocking { session.play() } }

    assertThat(elapsed).isLessThan(SHORT_PROOF_MS)
    assertThat(session.playback.failure).isNull()
  }

  // ---- volume, and ending the session ------------------------------------------------------------

  @Test
  fun `volume is written to the renderer and read back from it`() {
    val session = session()

    runBlocking { session.setVolumePercent(17) }

    assertThat(runBlocking { UpnpRenderer(device(), SoapClient(http), http).volume() }).isEqualTo(17)
    assertThat(session.playback.volumePercent).isEqualTo(17)
    // ...and loading takes the device's own level rather than assuming one, so a speaker somebody
    // turned down by hand does not show a slider at 30%.
    runBlocking { session.setQueue(THREE_TRACKS) }
    assertThat(session.playback.volumePercent).isEqualTo(17)
  }

  @Test
  fun `releasing stops the renderer and revokes every published token`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    val published = URI(fake.soapRequests.last { it.action == "SetAVTransportURI" }.arguments!![1].second).path
    assertThat(registry.resolve(published)).isNotNull

    runBlocking { session.release() }

    assertThat(fake.currentTransportState()).isEqualTo("STOPPED")
    // Every token revoked: a proxy still serving after a session ends is a capability left on the
    // LAN with nobody watching it.
    assertThat(registry.resolve(published)).isNull()
    assertThat(session.sessionState).isEqualTo(CastSessionState.Idle)
  }

  @Test
  fun `a session that is left while its route is unproved stops at once and sends nothing more`() {
    // The proof waits for a fetch, and whoever takes playback back revokes what would be fetched.
    // Sitting that out sent the `Stop` seconds later, into the next cast to the same speaker -- and
    // with renderer-direct on, the abandoned track was sent once more first.
    val session = session(router = router(allowRendererDirect = true))
    fake.fetchesMedia = false
    val playing = scope.launch { session.setQueue(THREE_TRACKS); session.play() }
    awaitCondition("the renderer to be told to play") { fake.soapRequests.any { it.action == "Play" } }

    val elapsed = kotlin.system.measureTimeMillis {
      session.leave()
      runBlocking { playing.join(); session.release() }
    }

    assertThat(elapsed).isLessThan(PROOF_TIMEOUT_MS / 2)
    assertThat(fake.currentTransportState()).isEqualTo("STOPPED")
    assertThat(sentToRenderer()).isEqualTo(1)
    // Nobody is told about a failure: the listener left, nothing went wrong.
    assertThat(sessionStates.filterIsInstance<CastSessionState.Failed>()).isEmpty()
  }

  @Test
  fun `only the track that is loaded can be fetched from this phone`() {
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    val first = servedPath()

    runBlocking { session.seekTo(1, 0L) }

    assertThat(servedPath()).isNotEqualTo(first)
    assertThat(registry.resolve(servedPath())).isNotNull
    assertThat(registry.resolve(first)).isNull()
  }

  @Test
  fun `releasing one session leaves what another one is serving alone`() {
    // Changing speakers: the old session is still saying goodbye while the new one is already
    // playing. Dropping every token there silences the speaker that was just chosen.
    val old = session()
    runBlocking { old.setQueue(THREE_TRACKS) }
    val new = session()
    runBlocking { new.setQueue(THREE_TRACKS) }

    runBlocking { old.release() }

    assertThat(registry.resolve(servedPath())).isNotNull
  }

  @Test
  fun `a session released after the renderer has gone still revokes its tokens`() {
    // The commonest reason a session is released is that the speaker went away, so a `Stop` that
    // throws must not be allowed to skip the revoke.
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    val published = URI(fake.soapRequests.last { it.action == "SetAVTransportURI" }.arguments!![1].second).path

    fake.disappear()
    runBlocking { session.release() }

    assertThat(registry.resolve(published)).isNull()
  }

  @Test
  fun `every change to the snapshot is announced, and the announcements carry the changes`() {
    // Task 9 passes `SimpleBasePlayer::invalidateState` here, and Media3 derives every listener
    // callback -- `onIsPlayingChanged`, `onMediaItemTransition`, `onPositionDiscontinuity` -- from
    // the diff between the snapshots it reads afterwards. A change that does not announce itself is
    // a callback that never fires, which for a book cast to a speaker is a position never recorded.
    val session = session()
    runBlocking { session.setQueue(THREE_TRACKS); session.play() }
    awaitPlaying()
    fake.advance(5_000L)
    awaitCondition("the renderer reported 5 s") { session.playback.positionMs >= 5_000L }

    val positions = snapshots.map { it.positionMs }.distinct()
    assertThat(snapshots.size).isGreaterThan(3)
    assertThat(positions).hasSizeGreaterThan(1)
    // ...and whatever the session reports right now was announced, so the callback is not firing on
    // a stale value. Read once: the poll is still running, and comparing two live reads would race.
    assertThat(snapshots).contains(session.playback)
  }

  // ---- harness -----------------------------------------------------------------------------------

  private fun device(): CastDevice = CastDevice.from(
    DeviceDescription.parse(http.exchange(fake.descriptionUrl, "GET").bodyText(), fake.descriptionUrl),
    fake.descriptionUrl,
  )!!

  private fun router(
    allowRendererDirect: Boolean = false,
    localAddress: (InetAddress) -> InetAddress? = LocalAddress::towards,
    proofTimeoutMs: Long = PROOF_TIMEOUT_MS,
  ) = CastRouter(
    proxy,
    registry,
    // A lambda as of Plan 6 Task 12, because the production value is a stored setting a user can
    // change between casts; every call site here still passes a plain `Boolean`.
    { allowRendererDirect },
    localAddress,
    // The renderer is on loopback and really does fetch, so the proof is taken rather than skipped:
    // asserting on a route the fast path waved through would assert nothing about routing.
    { _, _ -> false },
    proofTimeoutMs,
  )

  private fun session(
    strictness: FakeRenderer.Strictness = FakeRenderer.Strictness(),
    identity: FakeRenderer.Identity = FakeRenderer.Identity(),
    router: CastRouter? = null,
  ): CastSession {
    fake = FakeRenderer(strictness, identity).also { closeables += it; it.start() }
    val device = device()
    session = CastSession(
      device = device,
      renderer = UpnpRenderer(device, SoapClient(http), http),
      router = router ?: router(),
      scope = scope,
      pollIntervalMs = POLL_MS,
      onPlaybackChanged = { snapshots += session.playback },
      onSessionStateChanged = { sessionStates += it },
    )
    return session
  }

  /** The path the renderer was last told to fetch, off its own recorded request. */
  private fun servedPath(): String =
    URI(fake.soapRequests.last { it.action == "SetAVTransportURI" }.arguments!![1].second).path

  private fun sentToRenderer(): Int = fake.soapRequests.count { it.action == "SetAVTransportURI" }

  private fun playToTheEnd(session: CastSession) {
    fake.advance(TRACK_MS - 1_000L)
    awaitCondition("the last seconds were heard") { session.playback.positionMs >= TRACK_MS - 1_000L }
    fake.finishTrack(FakeRenderer.EndOfTrack.REWINDS)
  }

  /** A `Stop` from outside this session -- somebody pressing the button on the speaker. */
  private fun hardwareStop() = runBlocking {
    UpnpRenderer(device(), SoapClient(http), http).stop()
  }

  /** Recorded `GetTransportInfo`s. A hung-up request never reaches the recorder; a faulted one does. */
  private fun pollCount(): Int = fake.soapRequests.count { it.action == "GetTransportInfo" }

  private fun awaitPlaying() =
    awaitCondition("the renderer reported PLAYING") { session.playback.positionAdvancing }

  /** A bounded wait that fails loudly with what it did see, rather than a sleep that hopes. */
  private fun awaitCondition(what: String, predicate: () -> Boolean) {
    val deadline = System.nanoTime() + AWAIT_MS * 1_000_000L
    while (System.nanoTime() < deadline) {
      if (predicate()) return
      Thread.sleep(2L)
    }
    throw AssertionError(
      "timed out waiting for $what; playback=${session.playback}, sessionStates=$sessionStates",
    )
  }

  /** Serves whatever range it is asked for, out of one fixed body. */
  private class ConstantUpstream(private val content: ByteArray) : ProxyUpstream {
    /** Every URL whose length was asked for. */
    val measured = CopyOnWriteArrayList<String>()

    override fun totalLength(url: String): Long {
      measured += url
      return content.size.toLong()
    }

    override fun open(url: String, range: ByteRange): InputStream =
      content.copyOfRange(range.firstByte.toInt(), range.lastByte.toInt() + 1).inputStream()

    /** Artwork bytes, so a session that publishes a cover can be fetched as well as minted. */
    override fun readFully(url: String, maxBytes: Int): UpstreamBody =
      UpstreamBody(content, "image/webp")
  }

  private companion object {
    const val POLL_MS = 60L
    const val AWAIT_MS = 15_000L
    const val PROOF_TIMEOUT_MS = 6_000L
    const val SHORT_PROOF_MS = 400L
    const val TRACK_MS = 300_000L
    const val SHORT_TRACK_MS = 2_000L
    const val ERROR_OCCURRED = "ERROR_OCCURRED"

    /** In an edit: an item that was not in the queue before. */
    const val NEW = -1

    val CONTENT = ByteArray(4_096) { it.toByte() }
    val MP3: ServedMedia = ServedMedia.of("mp3", StreamFormat.Raw)

    /**
     * Three tracks, so index arithmetic is observable and a queue of one cannot make an off-by-one
     * look right. The upstream URLs are shaped like Navidrome's and carry **no** authentication
     * parameters, not even fabricated ones: a stream URL's `t` and `s` are password equivalents and
     * this repository does not write them down.
     */
    val THREE_TRACKS: List<CastSource> = (1..3).map { n ->
      CastSource(
        mediaId = "track-$n",
        title = "Track $n",
        artist = "Artist $n",
        albumTitle = "An Album",
        artworkUri = null,
        durationMs = TRACK_MS,
        isAudiobook = false,
        upstreamUrl = "https://nav.example/rest/stream?id=$n&format=raw",
        served = MP3,
      )
    }

    /**
     * An upstream URL whose path really does end in an extension, so the renderer-direct branch can
     * be observed **succeeding**. Nothing fetches it: that test switches the fake's media fetch off,
     * which is what makes the proof time out in the first place.
     */
    val EXTENSIONED_UPSTREAM: CastSource = THREE_TRACKS.first().copy(
      upstreamUrl = "http://127.0.0.1:1/media/track-1.mp3",
    )
  }
}
