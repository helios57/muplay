package io.github.helios57.nitrosonic.network

import io.github.helios57.nitrosonic.model.Album
import io.github.helios57.nitrosonic.model.AlbumListType
import io.github.helios57.nitrosonic.model.AlbumWithSongs
import io.github.helios57.nitrosonic.model.MusicLibrary
import io.github.helios57.nitrosonic.model.ScanStatus
import io.github.helios57.nitrosonic.model.SearchResults
import io.github.helios57.nitrosonic.model.ServerCapabilities
import io.github.helios57.nitrosonic.model.ServerInfo
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.PlaylistWithSongs
import io.github.helios57.nitrosonic.model.Song
import io.github.helios57.nitrosonic.model.StreamFormat
import io.github.helios57.nitrosonic.model.SubsonicCredentials

/**
 * Everything the data layer asks of a Subsonic server, as one interface.
 *
 * This is a **port**, not a domain layer and not a use-case class: it declares no behaviour of
 * its own, adds no method [SubsonicClient] does not already implement, and exists for exactly one
 * reason — a test needs to be able to make a *specific call* fail at a *specific point*. The
 * sync engine's most important property is that a failure part-way through a reconcile must not
 * advance the watermark, and there is no way to make a real Navidrome fail on the fourth of
 * seven calls on demand. A hand-written fake implementing this interface can, with no mock
 * framework anywhere near the build.
 *
 * Every scoped method takes `musicFolderId` as a **non-null `Int`**. That is the structural half
 * of this project's defence against the scoping trap: Navidrome silently ignores a
 * `musicFolderId` it cannot parse and widens the response to every library with `status: "ok"`,
 * so a blank or non-numeric value is a scope leak that no response assertion can detect. An `Int`
 * rendered with `toString()` can never be blank or non-numeric.
 */
interface SubsonicSource {

  suspend fun ping(): ServerInfo

  suspend fun getMusicFolders(): List<MusicLibrary>

  suspend fun getScanStatus(): ScanStatus

  /**
   * One page of albums from one library. [size] is clamped to the protocol maximum of 500;
   * [offset] pages through. A page shorter than [size] is the last page — and a past-the-end
   * offset returns an empty list, not an error (confirmed live: the server sends
   * `"albumList2": {}`).
   */
  suspend fun getAlbumList2(
    musicFolderId: Int,
    type: AlbumListType,
    size: Int,
    offset: Int,
  ): List<Album>

  /**
   * One album and its tracks. [musicFolderId] is **not sent** — the endpoint takes only an id —
   * and exists solely to stamp the library the caller already scoped by onto the results.
   */
  suspend fun getAlbum(albumId: String, musicFolderId: Int): AlbumWithSongs

  suspend fun search3(
    query: String,
    musicFolderId: Int,
    artistCount: Int,
    albumCount: Int,
    songCount: Int,
  ): SearchResults

  /**
   * One page of **every** song in one library: `search3` with an empty query, songs only, from
   * [offset]. [size] is clamped to 500.
   *
   * This is what makes a first sync of a large library minutes rather than an hour: one request
   * per 500 songs instead of one `getAlbum` per album. OpenSubsonic requires servers to answer an
   * empty query with everything, for offline sync. A short page is the last page.
   *
   * **Null means "this source cannot list songs in bulk"**, and the caller falls back to reading
   * album by album. The default is null so a hand-written fake does not have to implement it,
   * and so a source that cannot do it says so rather than answering with an empty library.
   */
  suspend fun songPage(musicFolderId: Int, size: Int, offset: Int): List<Song>? = null

  /**
   * Random songs from one library — the server side of library-scoped shuffle. [size] is clamped
   * to 500, which Navidrome enforces silently.
   */
  suspend fun getRandomSongs(musicFolderId: Int, size: Int): List<Song>

  /**
   * Every playlist the signed-in user can see.
   *
   * Deliberately unscoped: `getPlaylists` has no `musicFolderId` parameter, and a playlist's
   * entries may come from any library. See [io.github.helios57.nitrosonic.model.Playlist].
   */
  suspend fun getPlaylists(): List<Playlist>

  /**
   * One playlist and its entries, in the server's order.
   *
   * [musicFolderId] is a **stamp**, not a request parameter — `getPlaylist` takes only `id` — and
   * it is the same compromise [getAlbum] makes for the same reason: no Subsonic response carries a
   * library id, and `Song.libraryId` is the only thing this app has to tell music from audiobooks.
   * A caller that knows better (one holding the mirror, where every song's real library is
   * recorded) is expected to correct it; `PlaylistRepository` does exactly that.
   */
  suspend fun getPlaylist(playlistId: String, musicFolderId: Int): PlaylistWithSongs

  /**
   * An authenticated cover-art URL. Not `suspend`: it opens no connection, it builds a URL.
   *
   * The URL carries a **fresh salt**, so two calls for the same art produce different strings.
   * Any image loader that keys its cache on the URL will therefore never hit that cache — see
   * `:feature:library`'s `CoverArt.kt`, which supplies an explicit, art-id-derived cache key for
   * exactly this reason.
   */
  fun coverArtUrl(coverArtId: String, sizePx: Int?): String

  /**
   * An authenticated `/rest/stream` URL for one song. Not `suspend`: it opens no connection, it
   * builds a URL.
   *
   * Handed to Media3, which fetches it with **its own** HTTP stack and none of this client's
   * interceptors, so every credential has to be in the string. It carries a **fresh salt**, so two
   * calls for the same song produce different strings — see [coverArtUrl] for the same property
   * and `:core:media`'s `TrackIdCacheKeyFactory` for why that makes a URL-derived cache key
   * unusable.
   *
   * [format] is a [StreamFormat], never a `String`: the global constraints say stream requests
   * force `raw` or `mp3` and **never** Opus, and the way to enforce that is to make `opus`
   * unrepresentable rather than to check for it.
   */
  /**
   * [timeOffsetSeconds] is the `transcodeOffset` extension's `timeOffset`: it starts the
   * **transcode** that many seconds into the track, which is the only way to seek a live transcode
   * at all. One carries no `Content-Length` and answers `Accept-Ranges: none` (see [StreamFormat.Raw]
   * and `LiveNavidromeTest`), so there are no byte ranges to seek with and the seek has to happen
   * server-side, by re-issuing the URI.
   *
   * `null` -- the default -- sends no `timeOffset` at all, so every call written before this
   * parameter existed still asks for exactly what it asked for. `0` is **not** the same as `null`
   * and is sent: it is what "re-issue this stream from the top" means, and collapsing it to absence
   * would make the re-issue path untestable at its own boundary.
   *
   * Ignored for [StreamFormat.Raw], where a real `Range` request is available and strictly better,
   * and where a parameter the server ignores is a parameter a reader misreads -- the same reasoning
   * that keeps `maxBitRate` off a raw request. Ask for an offset only when the server advertises
   * `transcodeOffset`; `:core:media`'s `TranscodeOffsetSupport` is that gate and [capabilities] is
   * how it asks.
   */
  fun streamUrl(songId: String, format: StreamFormat, timeOffsetSeconds: Int? = null): String

  /**
   * The result of OpenSubsonic capability negotiation for this server.
   *
   * Plan 1 built the three-tier negotiation and [io.github.helios57.nitrosonic.model.ServerCapabilities]; until this
   * method existed nothing in the running app could ask it anything, so spec section 4's
   * *"unsupported features are silent no-ops, not errors"* had never once been applied to a
   * Subsonic feature. This is the way in, and `transcodeOffset` is its first question.
   *
   * `suspend`, unlike [streamUrl] and [coverArtUrl], because it really does talk to the server --
   * `ping` first, and `getOpenSubsonicExtensions` only if that reported OpenSubsonic support.
   */
  /**
   * Stores the authenticating user's rating for one song, 1..5, or `0` to clear it.
   *
   * Per user by construction -- the rating belongs to the account this request authenticates as --
   * which is what lets the thumbs be personal without this app having a user model of its own.
   */
  suspend fun setRating(songId: String, rating: Int)

  /** Creates a playlist owned by the authenticating user and returns it. */
  suspend fun createPlaylist(name: String, songIds: List<String>): Playlist

  /**
   * Adds songs by id and removes them by **position**.
   *
   * Two measured cautions, both against the CI Navidrome. Adding a song that is already a member
   * appends a **duplicate** rather than being ignored, so a caller that maintains a set has to
   * check membership itself. And removal is index-based, so removing by identity costs a
   * [getPlaylist] first to find the position. Neither mistake is reported: an id the server does not
   * know and a position the playlist does not have both answer `ok`, and nothing happens.
   */
  suspend fun updatePlaylist(
    playlistId: String,
    songIdsToAdd: List<String>,
    songIndexesToRemove: List<Int>,
  )

  suspend fun renamePlaylist(playlistId: String, name: String)

  /** Deletes the playlist for everybody who can see it. Its songs are not touched. */
  suspend fun deletePlaylist(playlistId: String)

  suspend fun capabilities(): ServerCapabilities
}

/**
 * Builds a [SubsonicSource] for a given set of credentials.
 *
 * A factory rather than an injectable singleton because the credentials are not known until the
 * user types them, and they change when the user signs into a different server. Repositories
 * inject this and the credential store, and build a source per operation.
 */
fun interface SubsonicSourceFactory {
  fun create(credentials: SubsonicCredentials): SubsonicSource
}

/** The production factory: a real [SubsonicClient], with its real Retrofit stack. */
object DefaultSubsonicSourceFactory : SubsonicSourceFactory {
  override fun create(credentials: SubsonicCredentials): SubsonicSource = SubsonicClient(credentials)
}
