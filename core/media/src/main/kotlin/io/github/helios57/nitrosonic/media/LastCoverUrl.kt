package io.github.helios57.nitrosonic.media

/**
 * The last cover URL made, for as long as the same cover is asked for.
 *
 * A Subsonic URL gets a new salt each time it is made, so making one per clock tick made every
 * [PlaybackState] different from the one before it, and every screen that shows one drew itself
 * again for a picture that had not changed. One entry is enough: one cover is showing.
 *
 * [account] is compared by equality and only told apart; it is the `SubsonicSource` in the app.
 */
internal class LastCoverUrl {

  private class Made(val account: Any, val coverArtId: String, val sizePx: Int, val url: String)

  @Volatile
  private var last: Made? = null

  fun of(account: Any, coverArtId: String, sizePx: Int, make: () -> String): String {
    last?.let {
      if (it.account == account && it.coverArtId == coverArtId && it.sizePx == sizePx) return it.url
    }
    return make().also { last = Made(account, coverArtId, sizePx, it) }
  }
}
