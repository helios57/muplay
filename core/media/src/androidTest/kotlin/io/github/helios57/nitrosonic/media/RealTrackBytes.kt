package io.github.helios57.nitrosonic.media

import io.github.helios57.nitrosonic.model.Song
import io.github.helios57.nitrosonic.model.StreamFormat
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import io.github.helios57.nitrosonic.network.SubsonicClient
import io.github.helios57.nitrosonic.network.SubsonicSource
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Real audio, off the real container, through the real stream URL.
 *
 * Not a fixture copied into `src/androidTest/assets`: `ci/seed-fixtures.sh` builds those four
 * files and `ci/fixtures.md5` pins them, and a second copy is a second thing to keep in sync that
 * nothing checks. `.forgejo/workflows/e2e.yml` starts the container and `ci/prepare-emulator.sh`
 * sets up `adb reverse tcp:4533 tcp:4533`, so `http://localhost:4533` reaches it from the guest.
 *
 * One helper for the whole module rather than a private copy per test class: two ways to fetch the
 * same bytes is two things to keep pointing at the same container.
 *
 * **One client, and the fixtures fetched once.** Every method here used to build a fresh
 * `OkHttpClient` *and* a fresh `SubsonicClient` (which builds a second `OkHttpClient` of its own
 * inside Retrofit) per call, from a `@Before` that runs per test method: twenty-two real HTTP
 * fetches for one run of [MediaCacheTest], and as many connection pools and dispatcher thread
 * pools, none of them ever shut down. The bytes cannot change while a suite runs -- the container
 * is seeded once and this project's own note forbids reseeding it underneath a live run -- so
 * they are fetched once per process and handed out afterwards. Deliberately not thread-safe:
 * instrumented tests run their lifecycle methods on one thread, and a lock here would be
 * machinery for a concurrency that does not exist.
 */
object RealTrackBytes {

  /** Reached from inside the emulator via `adb reverse tcp:4533 tcp:4533` -- ci/prepare-emulator.sh. */
  const val NAVIDROME_URL = "http://localhost:4533"
  const val MUSIC_LIBRARY_ID = 1

  /**
   * `ci/navidrome.compose.yml`'s second library, mounted at `/audiobooks`, and wired as
   * `Audiobooks` by `ci/configure-libraries.sh`.
   */
  const val AUDIOBOOK_LIBRARY_ID = 2

  private const val MP3_SUFFIX = "mp3"
  private const val OPUS_SUFFIX = "opus"

  private val http: OkHttpClient by lazy { OkHttpClient() }

  private val client: SubsonicClient by lazy {
    SubsonicClient(
      SubsonicCredentials(baseUrl = NAVIDROME_URL, username = "admin", password = "testpass"),
    )
  }

  private var tracks: List<Song>? = null
  private var books: List<Song>? = null
  private val bytesById = mutableMapOf<String, ByteArray>()

  /** Every song in the seeded music library, in title order. */
  private suspend fun allMusic(): List<Song> =
    tracks ?: client.getRandomSongs(musicFolderId = MUSIC_LIBRARY_ID, size = SubsonicClient.MAX_RANDOM_SONGS)
      .sortedBy { it.title }
      .also { tracks = it }

  /**
   * The three seeded **mp3** music tracks, in title order — "Track 1", "Track 2", "Track 3".
   *
   * Filtered rather than taken whole, and the filter is the interesting part. Plan 3 Task 12 added
   * a fourth song to this library, `Offset Track`: thirty seconds of Opus, which
   * `StreamFormat.forSuffix` forces through Navidrome's transcoder and whose first ten seconds are
   * digital silence. Every consumer of this list assumes the opposite of all three of those --
   * `MediaCacheTest` asserts the two tracks it draws are the same *length* because the mp3s are one
   * recipe, `GaplessTest` measures the joins of a three-track queue, and `GainAudioProcessorTest`
   * plays a fixture to the end. Sorted by title, `Offset Track` would have arrived at index 0 of
   * all of them.
   *
   * [opusTrack] is where that file is reached deliberately.
   */
  suspend fun musicTracks(): List<Song> = allMusic().filter { it.suffix.equals(MP3_SUFFIX, true) }

  /**
   * The corpus's one Opus file — the only track this app's own playback path transcodes, and
   * therefore the only one whose seek goes through `timeOffset`. See `ci/seed-fixtures.sh` for the
   * shape of its audio and why it has that shape.
   *
   * `single`, not `first`: if a second Opus file is ever seeded, "the Opus fixture" stops naming one
   * thing and every assertion built on its region boundaries needs re-reading rather than silently
   * picking whichever came back first.
   */
  suspend fun opusTrack(): Song = allMusic().single { it.suffix.equals(OPUS_SUFFIX, true) }

  /**
   * Every seeded audiobook **file**, longest first.
   *
   * The same shape and the same cache as [musicTracks], scoped to the other library. Added by Plan
   * 5 Task 5, which needs a file long enough that a stored position several seconds in is inside
   * it: the music fixtures are five seconds each, and a resume assertion on a five-second track is
   * satisfied by playback simply reaching the position on its own.
   *
   * Plan 4 Task 3's chapter suites use this rather than a second listing of the same library. They
   * arrived with one -- album-ordered, via `getAlbumList2` + `getAlbum` -- written before this
   * helper existed on master, and the merge of the two put **both** behind this same `books` field:
   * two different orderings, one cache, and whichever ran first silently decided what the other
   * one saw. Nothing about that conflicted textually. It was deleted rather than given its own
   * field because neither chapter suite needs an order at all: both look a file up by title.
   */
  suspend fun audiobookFiles(): List<Song> =
    books ?: client.getRandomSongs(musicFolderId = AUDIOBOOK_LIBRARY_ID, size = SubsonicClient.MAX_RANDOM_SONGS)
      .sortedByDescending { it.durationSeconds }
      .also { books = it }

  /** One seeded mp3 — the single track `NitrosonicDataSourceFactoryTest` plays. */
  suspend fun oneMp3Track(): ByteArray = bytesOf(musicTracks().first())

  suspend fun bytesOf(song: Song): ByteArray = bytesById.getOrPut(song.id) {
    val request = Request.Builder().url(rawStreamUrl(song)).build()
    http.newCall(request).execute().use { checkNotNull(it.body).bytes() }
  }

  /**
   * The raw (untranscoded) stream URL for [song], built by the one shared client.
   *
   * `GaplessTest` plays these URLs through a real player rather than fetching the bytes, so it
   * needs the URL and not the body — and it needs it from **this** client, because each call stamps
   * a fresh auth salt and a second client here would be a second place the credentials live. It
   * called `RealTrackBytes.client()` for it, which stopped compiling when that accessor became a
   * private `val` in the merge that made this object cache its fixtures (`42e88a0`); nobody
   * compiled this module's androidTest sources between that merge and Plan 3 Task 6, so the break
   * was invisible on master. Exposing the URL rather than the client keeps the credential-holding
   * object private, which is what that merge was for.
   */
  fun rawStreamUrl(song: Song): String = client.streamUrl(song.id, StreamFormat.Raw)

  /**
   * The one client, as the port production code injects.
   *
   * `ChapterRepository` builds its own stream URLs through a `SubsonicSourceProvider`, which is
   * the thing under test — so the test has to hand it a real source rather than a URL. Returning
   * **this** object's single client rather than letting a test construct one keeps the property
   * the accessor's removal was for: exactly one credential holder, and one connection pool, per
   * process. It is not a second place the credentials live.
   */
  fun source(): SubsonicSource = client

  /** Two genuinely different tracks' bytes — the pair [MediaCacheTest] needs for its control. */
  suspend fun twoDifferentTracks(): Pair<ByteArray, ByteArray> {
    val tracks = musicTracks()
    check(tracks.size >= 2) {
      "the seeded music library must hold at least two tracks, found ${tracks.size}"
    }
    return bytesOf(tracks[0]) to bytesOf(tracks[1])
  }
}
