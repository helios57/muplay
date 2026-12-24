package io.github.helios57.nitrosonic.library

import io.github.helios57.nitrosonic.database.OfflinePlaylist
import io.github.helios57.nitrosonic.media.DownloadActivity
import io.github.helios57.nitrosonic.media.StallCause

/** Where one playlist stands on this phone, as the playlist screen shows it. */
sealed interface OfflineStatus {
  data object NotKept : OfflineStatus

  data class Downloading(val done: Int, val total: Int) : OfflineStatus

  /** The downloader stopped with songs left, because of [cause]. */
  data class Paused(val done: Int, val total: Int, val cause: StallCause) : OfflineStatus

  data object Kept : OfflineStatus
}

/**
 * Complete wins over whatever the downloader is doing: it stalls on *some* song, which may belong
 * to another playlist, and a playlist whose every song is here is on the phone regardless.
 */
fun offlineStatus(saved: OfflinePlaylist?, activity: DownloadActivity): OfflineStatus = when {
  saved == null -> OfflineStatus.NotKept
  saved.downloaded >= saved.total -> OfflineStatus.Kept
  activity is DownloadActivity.Stalled -> OfflineStatus.Paused(saved.downloaded, saved.total, activity.cause)
  else -> OfflineStatus.Downloading(saved.downloaded, saved.total)
}

internal fun OfflineStatus.label(): String? = when (this) {
  OfflineStatus.NotKept -> null
  is OfflineStatus.Downloading -> "Downloading $done of $total…"
  is OfflineStatus.Paused -> "Download paused, $done of $total on this phone. ${cause.sentence()}"
  OfflineStatus.Kept -> KEPT_LABEL
}

private fun StallCause.sentence(): String = when (this) {
  StallCause.UNREACHABLE -> "The server could not be reached."
  StallCause.REFUSED -> "The server did not send the others."
  StallCause.NOT_STORED -> "The others could not be stored; the phone may be full."
  StallCause.METERED -> "The others were added later and wait for Wi-Fi."
}

/** Trying again changes nothing while the songs that are left wait for Wi-Fi. */
internal fun OfflineStatus.canRetry(): Boolean =
  this is OfflineStatus.Paused && cause != StallCause.METERED

/** The playlists list's one-line note beside a kept playlist. */
internal fun keptBadge(saved: OfflinePlaylist?): String? = when {
  saved == null -> null
  saved.downloaded >= saved.total -> KEPT_LABEL
  else -> "${saved.downloaded} of ${saved.total} on this phone"
}

internal const val KEPT_LABEL = "On this phone"
internal const val KEEP_OFFLINE_LABEL = "Keep on this phone"
internal const val REMOVE_OFFLINE_LABEL = "Remove from this phone"
internal const val KEPT_ONLY_NOTICE =
  "The server cannot be reached. Showing the playlists kept on this phone."
internal const val KEPT_COPY_NOTICE =
  "The server cannot be reached. This is the copy kept on this phone; only downloaded songs are listed."
internal const val OUT_OF_DATE_NOTICE =
  "The server cannot be reached. Showing what was there last time."
