package io.github.helios57.nitrosonic.cast.proxy

import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Navidrome refused because too many transcodes are already running.
 *
 * Spec section 4: *"Handle HTTP 429 -- Navidrome 0.62.0 added `Transcoding.MaxConcurrent`.
 * Unhandled, this looks like random playback failure."* Its own type, so [MediaProxyServer] can
 * answer **503 with `Retry-After`** rather than 502: 503 tells a renderer to try again, which it
 * can act on; 502 tells it the resource is broken, and a renderer that believes that stops.
 *
 * The message names no URL, on purpose. Every URL this package handles is a Navidrome stream URL
 * carrying `u`, `t` and `s`, and an exception message is the one string in this project that
 * reliably ends up in a bug report.
 */
class UpstreamThrottledException(val retryAfterSeconds: Long?) : IOException(
  // An `if` rather than `?.let { } ?: ""`: the `let` cannot return null, so the elvis's null arm is
  // a branch nothing can reach, and an unreachable arm is a coverage floor somebody later lowers.
  if (retryAfterSeconds == null) {
    "the upstream server is throttling this client"
  } else {
    "the upstream server is throttling this client, and asked for $retryAfterSeconds s before the next attempt"
  },
)

/**
 * When to retry an upstream refusal, and how long to wait.
 *
 * A separate object from the fetch for the same reason Plan 3 split `StreamRetryPolicy` out of its
 * Media3 adapter: it is arithmetic, and arithmetic belongs where a fast tier can hold it to a floor.
 *
 * **Deliberately not shared with Plan 3's `StreamRetryPolicy`**, which lives in `:core:media`.
 * `:core:cast` must not depend on `:core:media` -- the dependency runs the other way, and that is
 * what keeps this module free of Media3 and therefore inside Tier 1. Two small pieces of backoff
 * arithmetic in two modules is the price of that boundary. If a third appears, promote one to
 * `:core:model`.
 */
object ProxyRetry {

  const val TOO_MANY_REQUESTS: Int = 429

  /**
   * The last attempt number that may be followed by another, so **at most `MAX_ATTEMPTS + 1`
   * requests** reach the origin and at most `MAX_ATTEMPTS` waits happen between them.
   *
   * Spelled out because the off-by-one is the whole question: at 4 this is five requests and
   * 0.5 + 1 + 2 + 4 = 7.5 s of patience, which is about a renderer's own timeout. Pinned by
   * `ProxyUpstreamTest`'s `an origin that never stops refusing gives up...`, which counts the
   * requests an origin really received rather than reading this comment.
   */
  const val MAX_ATTEMPTS: Int = 4
  const val BASE_BACKOFF_MS: Long = 500L
  const val MAX_BACKOFF_MS: Long = 8_000L

  /** How often, and how many times, a transcode that is still being made is asked for its length. */
  const val LENGTH_RETRY_MS: Long = 500L
  const val LENGTH_ATTEMPTS: Int = 60

  /**
   * How long to wait before attempt [attempt] + 1, or `null` to stop.
   *
   * `null` for any status that is not 429: a 404 is not transient and retrying it wastes a
   * renderer's patience on a track that will never arrive.
   *
   * The result is clamped into `0..`[MAX_BACKOFF_MS] from **both** ends. The upper clamp is the
   * obvious one; the lower one is not decoration either -- `Retry-After: -5` is a header a peer can
   * send, and a negative delay reaches `Thread.sleep` as an `IllegalArgumentException` thrown out
   * of a fetch whose caller is guarding an `IOException`.
   */
  fun retryDelayMs(responseCode: Int, retryAfterHeader: String?, attempt: Int): Long? {
    if (responseCode != TOO_MANY_REQUESTS) return null
    if (attempt > MAX_ATTEMPTS) return null
    // The server's own number wins where the two disagree -- it knows how loaded it is and this
    // client does not. The HTTP-date form is not parsed: parsing it needs a clock, for a header
    // Navidrome has never been observed to send, and falling through to the backoff is a correct
    // answer rather than an oversight.
    retryAfterHeader?.toLongOrNull()?.let { return (it * MILLIS_PER_SECOND).coerceIn(0L, MAX_BACKOFF_MS) }
    return (BASE_BACKOFF_MS shl (attempt - 1)).coerceIn(0L, MAX_BACKOFF_MS)
  }

  private const val MILLIS_PER_SECOND = 1_000L
}

/**
 * A whole small resource and the type the **origin** declared for it.
 *
 * Not a `data class`: the only field worth comparing is a `ByteArray`, whose generated `equals`
 * compares identity, and a value type whose equality silently means identity is the kind of thing
 * an assertion later reads the wrong way.
 *
 * [contentType] is `null` when the origin sent none. The caller decides what to serve then; this
 * type reports what was said, including "nothing".
 */
class UpstreamBody(val bytes: ByteArray, val contentType: String?)

/**
 * Where the proxy gets the bytes.
 *
 * A small interface, so the server's status and header logic is testable without a network -- and
 * so that the one implementation that *does* use the network is small enough to read.
 */
interface ProxyUpstream {

  /**
   * The resource's total length, or `null` when the origin will not say.
   *
   * `null` is a real answer rather than a failure, and [MediaProxyServer] turns it into a 502
   * rather than into a 200 a renderer cannot tell the end of.
   *
   * May take a while: a transcode has no length until it is whole.
   *
   * @throws UpstreamThrottledException when the origin answered 429 until this client gave up.
   */
  fun totalLength(url: String): Long?

  /** Exactly the bytes in [range]. The caller closes the stream. */
  fun open(url: String, range: ByteRange): InputStream

  /**
   * The **whole** resource, or `null` when it is longer than [maxBytes] or the origin refused.
   *
   * For cover art, and only for cover art. Navidrome's `/rest/getCoverArt` was measured to answer
   * `200` with `Transfer-Encoding: chunked`, no `Content-Length`, and to ignore `Range` outright --
   * so [totalLength] cannot learn its size and [open] cannot ask for part of it. Reading it whole
   * is the only way to serve a renderer an accurate `Content-Length`, which is what a renderer
   * needs to display an image at all. See [PublishedArtwork].
   *
   * `null` rather than a throw for an over-long body, because the caller's answer to both is the
   * same status and neither is exceptional: an origin serving a 50 MB "cover" is a configuration,
   * not a fault. [maxBytes] exists because this reads into the heap of a phone.
   *
   * @throws UpstreamThrottledException when the origin answered 429 until this client gave up.
   */
  fun readFully(url: String, maxBytes: Int): UpstreamBody?
}

/**
 * Navidrome, over **OkHttp**, and this is the one place in `:core:cast` where OkHttp belongs.
 *
 * The split is deliberate and the reasoning is on `LocalNetworkOnly`: traffic to a **renderer** is
 * plain HTTP on the LAN and goes through this module's own socket client, which enforces the
 * private-address rule in code; traffic to **Navidrome** is HTTPS to a real origin with redirects,
 * TLS and a 429 policy, and it goes through the library the rest of the project already uses --
 * still subject to the platform's network security policy, which is exactly where it should be.
 * `ConventionTest`'s `only the cast module's proxy package may reach for OkHttp` is what keeps
 * that split from being a comment.
 *
 * The length is learned with a **one-byte range probe** rather than a `HEAD`. Spec section 4
 * verified against a real container that `format=raw` honours RFC 7233 and always sends
 * `Content-Length`, so a `bytes=0-0` request is guaranteed to come back `206` with
 * `Content-Range: bytes 0-0/N`. Whether `/rest/stream` answers a `HEAD` is a separate question
 * `LiveNavidromeProxyTest` measures and pins -- and the answer, measured against
 * `deluan/navidrome:0.63.2`, is *yes, with an accurate `Content-Length`, for `format=raw`*. The
 * probe stays anyway: it costs one byte, it is right for both answers, and it does not depend on
 * Navidrome continuing to implement `HEAD`.
 *
 * @param sleep how the backoff waits. A seam, so `ProxyUpstreamTest` can observe the delays this
 *   class actually asks for -- four attempts of real backoff is eight seconds of a unit suite, and
 *   a test that sleeps them is a test nobody runs. Production passes `Thread::sleep`.
 */
class OkHttpProxyUpstream(
  private val client: OkHttpClient,
  private val sleep: (Long) -> Unit = Thread::sleep,
) : ProxyUpstream {

  /**
   * The first request for a transcode starts it, and is answered live: 200, audio, no length. Once
   * it is whole Navidrome serves the same URL as an ordinary file -- a second later for a song, half
   * a minute for a long one. So that answer, and only that one, is asked for again.
   */
  override fun totalLength(url: String): Long? {
    repeat(ProxyRetry.LENGTH_ATTEMPTS) {
      val beingMade = fetch(url, "bytes=0-0").use { response ->
        // `bytes 0-0/12345` -> 12345.
        response.header("Content-Range")?.let { return it.substringAfterLast('/').toLongOrNull() }
        response.isSuccessful && response.header("Content-Type").orEmpty().startsWith("audio/")
      }
      if (!beingMade) return null
      sleep(ProxyRetry.LENGTH_RETRY_MS)
    }
    return null
  }

  /**
   * No `Range` header at all, which is the point: the origins this is used against ignore one, and
   * sending a header a peer ignores makes the request look like something it is not to anyone
   * reading a capture. The body is read with a **hard cap and one byte of headroom**, so "exactly
   * at the limit" and "over it" are distinguishable rather than both truncating silently.
   */
  override fun readFully(url: String, maxBytes: Int): UpstreamBody? =
    fetch(url, range = null).use { response ->
      if (!response.isSuccessful) return@use null
      val source = response.body.byteStream()
      val buffer = ByteArrayOutputStream()
      // `DEFAULT_BUFFER_SIZE` rather than a constant of this file's own: a new top-level `const`
      // compiles to a `ProxyUpstreamKt` facade class that would then appear, empty, in every
      // coverage report this module produces.
      val chunk = ByteArray(DEFAULT_BUFFER_SIZE)
      while (buffer.size() <= maxBytes) {
        val read = source.read(chunk)
        if (read <= 0) break
        buffer.write(chunk, 0, read)
      }
      if (buffer.size() > maxBytes) null
      else UpstreamBody(buffer.toByteArray(), response.header("Content-Type"))
    }

  override fun open(url: String, range: ByteRange): InputStream {
    val response = fetch(url, "bytes=${range.firstByte}-${range.lastByte}")
    // The response is NOT closed here: the caller streams the body and closes it. Closing the
    // stream closes the response, which is what returns the connection -- so the wrapper below is
    // the whole reason this returns a stream rather than a `Response` the caller must remember to
    // release as well.
    return object : FilterInputStream(response.body.byteStream()) {
      override fun close() {
        super.close()
        response.close()
      }
    }
  }

  /**
   * One ranged GET, retried while Navidrome says 429. The caller closes the response.
   *
   * The loop is here rather than in an OkHttp `Interceptor` because the decision to give up has to
   * become an [UpstreamThrottledException] carrying the server's own `Retry-After`, which the
   * proxy passes on to the renderer -- an interceptor would have to throw the same thing anyway,
   * from further away from the header it read.
   */
  private fun fetch(url: String, range: String?): Response {
    var attempt = 1
    while (true) {
      val request = Request.Builder().url(url)
        .apply { range?.let { header("Range", it) } }
        .build()
      val response = client.newCall(request).execute()
      if (response.code != ProxyRetry.TOO_MANY_REQUESTS) return response
      val retryAfter = response.header("Retry-After")
      val delayMs = ProxyRetry.retryDelayMs(response.code, retryAfter, attempt)
      response.close()
      if (delayMs == null) throw UpstreamThrottledException(retryAfter?.toLongOrNull())
      sleep(delayMs)
      attempt += 1
    }
  }
}
