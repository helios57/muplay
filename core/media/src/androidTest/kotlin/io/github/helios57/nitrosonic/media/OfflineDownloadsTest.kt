package io.github.helios57.nitrosonic.media

import android.content.Context
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.database.MirrorMapper
import io.github.helios57.nitrosonic.database.NitrosonicDatabase
import io.github.helios57.nitrosonic.database.OfflineRepository
import io.github.helios57.nitrosonic.database.OftenPlayedSettings
import io.github.helios57.nitrosonic.database.SongPlayRepository
import io.github.helios57.nitrosonic.database.entity.AlbumEntity
import io.github.helios57.nitrosonic.database.entity.KeptSongsUsage
import io.github.helios57.nitrosonic.database.entity.LibraryEntity
import io.github.helios57.nitrosonic.database.entity.PlaylistEntity
import io.github.helios57.nitrosonic.database.entity.PlaylistSongEntity
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.Song
import java.io.File
import java.io.IOException
import java.time.Clock
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Saved playlists and often-played songs, end to end against the real container: a saved song's bytes land in the offline
 * cache, and playback's own data source then serves them **with the network refused** -- which is
 * the only observation that means "plays offline". Counting requests would not do: the streaming
 * cache below could satisfy a count with no offline cache at all.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class OfflineDownloadsTest {

  private val context = ApplicationProvider.getApplicationContext<Context>()
  private lateinit var db: NitrosonicDatabase
  private lateinit var dir: File
  private lateinit var streaming: Cache
  private lateinit var offline: Cache
  private lateinit var credentials: File
  private lateinit var tracks: List<Song>
  private lateinit var started: OfflineDownloads

  private val noNetwork = Call.Factory { throw IOException("this test has no network") }

  @Before
  fun setUp(): Unit = runBlocking {
    tracks = RealTrackBytes.musicTracks().take(2)
    check(tracks.size == 2) { "the seeded music library must hold two mp3 tracks" }
    db = Room.inMemoryDatabaseBuilder(context, NitrosonicDatabase::class.java).build()
    db.libraryDao().mergeFromServer(listOf(LibraryEntity(tracks[0].libraryId, "Music", LibraryRole.MUSIC)))
    db.browseDao().replaceLibraryContents(
      libraryId = tracks[0].libraryId,
      artists = emptyList(),
      albums = tracks.mapNotNull { it.albumId }.distinct().map { id ->
        AlbumEntity(
          id = id, libraryId = tracks[0].libraryId, artistId = null, name = id, artistName = null,
          coverArtId = null, songCount = 0, durationSeconds = 0, sortName = id,
        )
      },
      songs = tracks.map(MirrorMapper::songEntity),
    )
    dir = File(context.cacheDir, "offline-test-${System.nanoTime()}")
    val database = StandaloneDatabaseProvider(context)
    streaming = MediaCache.create(context, File(dir, "streaming"), database = database)
    offline = MediaCache.createOffline(context, database, File(dir, "offline"))
  }

  @After
  fun tearDown() {
    // The downloader goes on by itself, and must not find its database and caches gone.
    stall.resumed.countDown()
    phone.unmetered = false
    if (::started.isInitialized) runBlocking { withTimeout(30_000) { started.job?.join() } }
    if (::streaming.isInitialized) streaming.release()
    if (::offline.isInitialized) offline.release()
    if (::dir.isInitialized) dir.deleteRecursively()
    if (::db.isInitialized) db.close()
    if (::credentials.isInitialized) credentials.delete()
  }

  private fun downloads(callFactory: Call.Factory): OfflineDownloads {
    val (provider, file) = fixedSubsonicSourceProvider(context, RealTrackBytes.source())
    credentials = file
    started = OfflineDownloads(
      OfflineRepository(db.offlineDao(), Clock.systemUTC()),
      provider,
      NitrosonicDataSourceFactory(callFactory, streaming, offline),
      offline,
      plays,
      settings,
      phone,
    )
    return started
  }

  private val plays by lazy { SongPlayRepository(db.songPlayDao(), db.browseDao(), Clock.systemUTC()) }
  private val settings by lazy {
    OftenPlayedSettings(PreferenceDataStoreFactory.create { File(dir, "playback.preferences_pb") })
  }

  /** At home on Wi-Fi with a phone full of space, unless a test says otherwise. */
  private val phone = object : PhoneConditions {
    @Volatile var unmetered = true

    @Volatile var usable = 100 * OftenPlayedPolicy.FREE_RESERVE_BYTES

    override fun isUnmetered() = unmetered

    override fun usableBytes() = usable
  }

  private suspend fun OfflineDownloads.played(song: Song, times: Int) =
    repeat(times) { recordPlay(song.id).join() }

  private suspend fun awaitKept(songs: Int): KeptSongsUsage =
    withTimeout(30_000) { plays.usage().first { it.songs == songs } }

  /** Plays [song] to its end through the shipped chain, as the player would. */
  private fun stream(song: Song) {
    val source = NitrosonicDataSourceFactory(OkHttpClient(), streaming, offline).create().createDataSource()
    source.open(DataSpec.Builder().setUri(RealTrackBytes.rawStreamUrl(song).toUri()).setKey(song.id).build())
    try {
      DataSourceUtil.readToEnd(source)
    } finally {
      source.close()
    }
  }

  /** A server that sends half of each song and then stops. */
  private val stall = HalfWayStall()

  private fun awaitHalfWay() =
    check(stall.reached.await(30, TimeUnit.SECONDS)) { "the download never got half-way" }

  private val playlist = Playlist("pl", "For the train", 2, 10, "admin", null)

  /** What playback reads for [song], through the shipped chain, with every request refused. */
  private fun playOffline(song: Song): ByteArray {
    val source = NitrosonicDataSourceFactory(noNetwork, streaming, offline).create().createDataSource()
    val spec = DataSpec.Builder()
      .setUri("http://localhost:4533/rest/stream?id=${song.id}".toUri())
      .setKey(song.id)
      .build()
    source.open(spec)
    return try {
      DataSourceUtil.readToEnd(source)
    } finally {
      source.close()
    }
  }

  @Test
  fun aSavedPlaylistPlaysWithTheNetworkRefused(): Unit = runBlocking {
    val downloads = downloads(OkHttpClient())

    downloads.save(playlist, tracks)
    val saved = withTimeout(60_000) { downloads.saved().first { it.singleOrNull()?.isComplete == true } }

    assertThat(saved.single().downloaded).isEqualTo(2)
    // Waited for: the last song is on the phone a moment before the work around it is over.
    withTimeout(10_000) { downloads.state.first { it == DownloadActivity.Idle } }
    tracks.forEach { song ->
      assertThat(playOffline(song)).describedAs(song.title).isEqualTo(RealTrackBytes.bytesOf(song))
    }
  }

  @Test
  fun anUnsavedSongIsNotServedOffline(): Unit = runBlocking {
    // The control for the test above: without the download, the same read must fail, or the test
    // above proves nothing about the offline cache.
    assertThatThrownBy { playOffline(tracks[0]) }.isInstanceOf(IOException::class.java)
  }

  @Test
  fun removingThePlaylistDeletesItsAudio(): Unit = runBlocking {
    val downloads = downloads(OkHttpClient())
    downloads.save(playlist, tracks)
    withTimeout(60_000) { downloads.saved().first { it.singleOrNull()?.isComplete == true } }

    downloads.remove(playlist.id)

    assertThat(offline.keys).isEmpty()
    assertThat(downloads.saved().first()).isEmpty()
    assertThatThrownBy { playOffline(tracks[0]) }.isInstanceOf(IOException::class.java)
  }

  /** What a refresh of the playlists stores for [playlist]. */
  private suspend fun theServerHas(songs: List<Song>) = db.playlistDao().storeSongs(
    PlaylistEntity(playlist.id, 0, playlist.name, songs.size, 10, "admin", null, songsRead = true),
    songs.mapIndexed { index, song ->
      PlaylistSongEntity(
        playlistId = playlist.id, position = index, songId = song.id, title = song.title,
        albumId = null, albumName = null, artistId = null, artistName = null, trackNumber = null,
        discNumber = null, durationSeconds = song.durationSeconds, suffix = song.suffix,
        coverArtId = null, replayGainTrackDb = null, replayGainAlbumDb = null, replayGainPeak = null,
      )
    },
  )

  @Test
  fun aSavedPlaylistFollowsTheServerOnceNothingIsMetered(): Unit = runBlocking {
    val downloads = downloads(OkHttpClient())
    downloads.save(playlist, tracks.take(1))
    withTimeout(60_000) { downloads.saved().first { it.singleOrNull()?.isComplete == true } }
    theServerHas(tracks.drop(1))

    phone.unmetered = false
    downloads.resume()
    withTimeout(30_000) { downloads.job?.join() }
    assertThat(offline.keys).describedAs("on mobile data").containsExactly(tracks[0].id)
    assertThat(downloads.saved().first().single().isComplete).isTrue

    phone.unmetered = true
    downloads.resume()
    withTimeout(60_000) { downloads.job?.join() }
    assertThat(offline.keys).describedAs("on Wi-Fi").containsExactly(tracks[1].id)
    assertThat(downloads.saved().first().single().isComplete).isTrue
    assertThat(playOffline(tracks[1])).isEqualTo(RealTrackBytes.bytesOf(tracks[1]))
  }

  @Test
  fun anUnreachableServerStallsAndSaysSoRatherThanMarkingAnything(): Unit = runBlocking {
    val downloads = downloads(noNetwork)

    downloads.save(playlist, tracks)
    val stalled = withTimeout(30_000) {
      downloads.state.first { it is DownloadActivity.Stalled }
    }

    assertThat((stalled as DownloadActivity.Stalled).cause).isEqualTo(StallCause.UNREACHABLE)
    assertThat(downloads.saved().first().single().downloaded).isZero
  }

  /** The way Navidrome answers for a file it cannot read: 200, and a document that is not audio. */
  private class Refuses(private val songId: String) : Interceptor {
    @Volatile var refusing = true

    override fun intercept(chain: Interceptor.Chain): Response {
      val request = chain.request()
      if (!refusing || request.url.queryParameter("id") != songId) return chain.proceed(request)
      return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        .header("Content-Type", "application/json")
        .body("""{"subsonic-response":{"status":"failed"}}""".toResponseBody("application/json".toMediaType()))
        .build()
    }
  }

  @Test
  fun aSongTheServerRefusesDoesNotKeepTheOthersWaiting(): Unit = runBlocking {
    val (first, second) = tracks.sortedBy { it.id } // The order they are fetched in.
    val server = Refuses(first.id)
    val downloads = downloads(OkHttpClient.Builder().addInterceptor(server).build())

    downloads.save(playlist, tracks)
    withTimeout(60_000) { downloads.job?.join() }

    assertThat(downloads.state.value).isEqualTo(DownloadActivity.Stalled(StallCause.REFUSED))
    assertThat(playOffline(second)).isEqualTo(RealTrackBytes.bytesOf(second))
    assertThat(downloads.saved().first().single().downloaded).isEqualTo(1)

    server.refusing = false
    downloads.resume()
    withTimeout(60_000) { downloads.saved().first { it.singleOrNull()?.isComplete == true } }
    assertThat(playOffline(first)).isEqualTo(RealTrackBytes.bytesOf(first))
  }

  @Test
  fun aSongAddedOnTheServerWaitsWhenTheWiFiGoesBeforeItsTurn(): Unit = runBlocking {
    val downloads = downloads(OkHttpClient())
    downloads.save(playlist, tracks.take(1))
    withTimeout(60_000) { downloads.saved().first { it.singleOrNull()?.isComplete == true } }
    theServerHas(tracks)
    // What the downloader does on Wi-Fi, and then it goes: the wish is written down, the song is not here.
    OfflineRepository(db.offlineDao(), Clock.systemUTC()).followServer()
    phone.unmetered = false

    downloads.resume()
    withTimeout(30_000) { downloads.job?.join() }
    assertThat(offline.keys).containsExactly(tracks[0].id)
    assertThat(downloads.state.value).isEqualTo(DownloadActivity.Stalled(StallCause.METERED))

    phone.unmetered = true
    downloads.resume()
    withTimeout(60_000) { downloads.saved().first { it.singleOrNull()?.isComplete == true } }
    assertThat(playOffline(tracks[1])).isEqualTo(RealTrackBytes.bytesOf(tracks[1]))
  }

  @Test
  fun signingOutDeletesEverySavedSong(): Unit = runBlocking {
    val downloads = downloads(OkHttpClient())
    downloads.save(playlist, tracks)
    withTimeout(60_000) { downloads.saved().first { it.singleOrNull()?.isComplete == true } }

    downloads.clearAudio()

    assertThat(offline.keys).isEmpty()
    assertThat(offline.getCachedBytes(tracks[0].id, 0, C.LENGTH_UNSET.toLong())).isZero
  }

  @Test
  fun signingOutDuringADownloadLeavesNothingOfItBehind(): Unit = runBlocking {
    val downloads = downloads(OkHttpClient.Builder().addInterceptor(stall).build())
    downloads.save(playlist, tracks)
    awaitHalfWay()

    downloads.clearAudio()
    delay(1_000) // The cut-off download needs a moment to close, and commits its half as it does.

    assertThat(offline.keys).isEmpty()
  }

  @Test
  fun aSongPlayedThreeTimesStaysOnThePhone(): Unit = runBlocking {
    val downloads = downloads(OkHttpClient())
    downloads.played(tracks[0], times = 3)
    downloads.played(tracks[1], times = 2)

    downloads.resume()
    val usage = awaitKept(1)

    val bytes = RealTrackBytes.bytesOf(tracks[0])
    assertThat(usage.bytes).isEqualTo(bytes.size.toLong())
    assertThat(playOffline(tracks[0])).isEqualTo(bytes)
    assertThat(offline.keys).describedAs("two plays are not often").containsExactly(tracks[0].id)
    assertThat(downloads.state.value).isEqualTo(DownloadActivity.Idle)
  }

  @Test
  fun onMobileDataOnlyWhatWasAlreadyStreamedIsKept(): Unit = runBlocking {
    val (streamed, notStreamed) = tracks
    stream(streamed)
    phone.unmetered = false
    val downloads = downloads(OkHttpClient())
    downloads.played(notStreamed, times = 5) // First in line, so it was considered and refused.
    downloads.played(streamed, times = 3)

    downloads.resume()
    awaitKept(1)
    assertThat(offline.keys).containsExactly(streamed.id)

    phone.unmetered = true
    downloads.resume()
    awaitKept(2)
    assertThat(playOffline(notStreamed)).isEqualTo(RealTrackBytes.bytesOf(notStreamed))
  }

  @Test
  fun aSongThatWasStreamedIsKeptWithoutTheNetwork(): Unit = runBlocking {
    stream(tracks[0])
    val downloads = downloads(noNetwork)
    downloads.played(tracks[1], times = 5) // Fails first; it must not keep the other one waiting.
    downloads.played(tracks[0], times = 3)

    downloads.resume()
    withTimeout(30_000) { while (plays.all().none { it.kept }) delay(20) }
    downloads.resume()
    awaitKept(1)
    streaming.removeResource(tracks[0].id)

    assertThat(playOffline(tracks[0])).isEqualTo(RealTrackBytes.bytesOf(tracks[0]))
    assertThat(downloads.state.value).describedAs("nobody asked for these").isEqualTo(DownloadActivity.Idle)
  }

  @Test
  fun clearingTheOftenPlayedSongsLeavesWhatAPlaylistKeeps(): Unit = runBlocking {
    val downloads = downloads(OkHttpClient())
    tracks.forEach { downloads.played(it, times = 3) }
    downloads.resume()
    awaitKept(2)
    downloads.save(playlist, tracks.take(1))
    withTimeout(30_000) { downloads.saved().first { it.singleOrNull()?.isComplete == true } }
    assertThat(awaitKept(1).bytes).describedAs("the shared song is the playlist's to account for")
      .isEqualTo(RealTrackBytes.bytesOf(tracks[1]).size.toLong())

    downloads.clearOftenPlayed()

    assertThat(offline.keys).containsExactly(tracks[0].id)
    assertThat(playOffline(tracks[0])).isEqualTo(RealTrackBytes.bytesOf(tracks[0]))
    assertThat(plays.all()).describedAs("the counts").isEmpty()
  }

  @Test
  fun removingAPlaylistLeavesTheSongThatIsPlayedOften(): Unit = runBlocking {
    val downloads = downloads(OkHttpClient())
    downloads.save(playlist, tracks)
    withTimeout(60_000) { downloads.saved().first { it.singleOrNull()?.isComplete == true } }
    phone.unmetered = false // The playlist's copy is all there is to take it from, and enough.
    downloads.played(tracks[0], times = 3)
    downloads.resume()
    withTimeout(30_000) { while (plays.all().none { it.sizeBytes != null }) delay(20) }

    downloads.remove(playlist.id)

    assertThat(offline.keys).containsExactly(tracks[0].id)
    assertThat(playOffline(tracks[0])).isEqualTo(RealTrackBytes.bytesOf(tracks[0]))
  }

  @Test
  fun aPhoneThatRunsFullLosesTheLeastPlayedSongFirst(): Unit = runBlocking {
    val downloads = downloads(OkHttpClient())
    downloads.played(tracks[0], times = 3)
    downloads.played(tracks[1], times = 4)
    downloads.resume()
    awaitKept(2)

    phone.usable = OftenPlayedPolicy.FREE_RESERVE_BYTES - 1
    downloads.resume()
    awaitKept(1)

    withTimeout(10_000) { while (offline.keys.size > 1) delay(20) }
    assertThat(offline.keys).containsExactly(tracks[1].id)
  }

  @Test
  fun turnedOffNothingIsCountedAndNothingNewIsKept(): Unit = runBlocking {
    val downloads = downloads(OkHttpClient())
    downloads.played(tracks[0], times = 3)
    settings.setEnabled(false)
    downloads.played(tracks[1], times = 3)

    downloads.resume()
    delay(1_000)
    assertThat(plays.all().map { it.songId }).containsExactly(tracks[0].id)
    assertThat(offline.keys).isEmpty()

    settings.setEnabled(true)
    downloads.resume()
    awaitKept(1)
  }

  @Test
  fun clearingDuringADownloadLeavesNothingOfItBehind(): Unit = runBlocking {
    val downloads = downloads(OkHttpClient.Builder().addInterceptor(stall).build())
    downloads.played(tracks[0], times = 3)
    downloads.resume()
    awaitHalfWay()

    downloads.clearOftenPlayed()
    stall.resumed.countDown()
    delay(1_000)

    assertThat(offline.keys).isEmpty()
    assertThat(plays.all()).isEmpty()
  }
}
