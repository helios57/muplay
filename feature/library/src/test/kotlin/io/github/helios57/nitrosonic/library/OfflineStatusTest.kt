package io.github.helios57.nitrosonic.library

import io.github.helios57.nitrosonic.database.OfflinePlaylist
import io.github.helios57.nitrosonic.database.StoredPlaylists
import io.github.helios57.nitrosonic.database.SyncFailure
import io.github.helios57.nitrosonic.media.DownloadActivity
import io.github.helios57.nitrosonic.media.StallCause
import io.github.helios57.nitrosonic.model.Playlist
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * What the playlist screens say about a playlist kept on the phone, and what the list shows when
 * the server cannot be reached -- which used to be an error and nothing else, saved or not.
 */
class OfflineStatusTest {

  private fun playlist(id: String) = Playlist(id, id, 3, 300, "admin", null)

  private fun saved(id: String, downloaded: Int, total: Int = 3) =
    OfflinePlaylist(playlist(id), total = total, downloaded = downloaded)

  @Test
  fun `a playlist nobody kept says nothing about it`() {
    assertThat(offlineStatus(null, DownloadActivity.Idle)).isEqualTo(OfflineStatus.NotKept)
    assertThat(OfflineStatus.NotKept.label()).isNull()
  }

  @Test
  fun `a playlist on its way counts what has arrived`() {
    val status = offlineStatus(saved("a", 1), DownloadActivity.Downloading("Track 2"))

    assertThat(status).isEqualTo(OfflineStatus.Downloading(1, 3))
    assertThat(status.label()).isEqualTo("Downloading 1 of 3…")
  }

  @Test
  fun `a stalled download says it paused rather than that it is still going`() {
    val status = offlineStatus(saved("a", 2), DownloadActivity.Stalled(StallCause.UNREACHABLE))

    assertThat(status).isEqualTo(OfflineStatus.Paused(2, 3, StallCause.UNREACHABLE))
    assertThat(status.label()).contains("paused").contains("2 of 3")
  }

  @Test
  fun `a stalled download names its own reason, and offers to try again where that can help`() {
    val paused = StallCause.entries.associateWith { OfflineStatus.Paused(2, 3, it) }

    assertThat(paused.mapValues { it.value.label()!!.substringAfter("on this phone. ") }).isEqualTo(
      mapOf(
        StallCause.UNREACHABLE to "The server could not be reached.",
        StallCause.REFUSED to "The server did not send the others.",
        StallCause.NOT_STORED to "The others could not be stored; the phone may be full.",
        StallCause.METERED to "The others were added later and wait for Wi-Fi.",
      ),
    )
    assertThat(paused.filterValues { it.canRetry() }.keys)
      .containsExactly(StallCause.UNREACHABLE, StallCause.REFUSED, StallCause.NOT_STORED)
    assertThat(OfflineStatus.Downloading(1, 3).canRetry()).isFalse
  }

  @Test
  fun `a complete playlist is on the phone, whatever the downloader is doing for another`() {
    val status = offlineStatus(saved("a", 3), DownloadActivity.Stalled(StallCause.UNREACHABLE))

    assertThat(status).isEqualTo(OfflineStatus.Kept)
    assertThat(status.label()).isEqualTo("On this phone")
  }

  @Test
  fun `a kept playlist whose songs all left the server is not downloading forever`() {
    assertThat(offlineStatus(saved("a", 0, total = 0), DownloadActivity.Idle)).isEqualTo(OfflineStatus.Kept)
  }

  @Test
  fun `an unreachable server shows the kept playlists instead of only an error`() {
    val state = playlistsContent(
      NOTHING_STORED, PlaylistsRefresh.Failed(SyncFailure.Unreachable),
      LibraryFilterState.Unknown,
      saved = listOf(saved("night", 3), saved("train", 1)),
    ) as PlaylistsUiState.Content

    assertThat(state.playlists.map { it.id }).containsExactly("night", "train")
    assertThat(state.showingKeptOnly).isTrue
    assertThat(state.emptyReason).isNull()
  }

  @Test
  fun `an unreachable server with nothing kept is still the error`() {
    assertThat(
      playlistsContent(NOTHING_STORED, PlaylistsRefresh.Failed(SyncFailure.Unreachable), LibraryFilterState.Unknown, saved = emptyList()),
    ).isEqualTo(PlaylistsUiState.Failed(SyncFailure.Unreachable))
  }

  @Test
  fun `a refusal is not hidden behind the kept playlists`() {
    // A rejected sign-in is something the listener must fix; covering it with an offline list
    // would leave them wondering why nothing new ever appears.
    val rejected = SyncFailure.SignInRejected(40)

    assertThat(playlistsContent(NOTHING_STORED, PlaylistsRefresh.Failed(rejected), LibraryFilterState.Unknown, listOf(saved("a", 3))))
      .isEqualTo(PlaylistsUiState.Failed(rejected))
  }

  @Test
  fun `the live list marks which playlists are kept`() {
    val state = playlistsContent(
      StoredPlaylists(listOf(playlist("a"), playlist("b")), emptyMap()),
      PlaylistsRefresh.Done(listed = 2),
      LibraryFilterState.Unknown,
      saved = listOf(saved("b", 1)),
    ) as PlaylistsUiState.Content

    assertThat(state.showingKeptOnly).isFalse
    assertThat(state.kept.keys).containsExactly("b")
    assertThat(keptBadge(state.kept["b"])).isEqualTo("1 of 3 on this phone")
    assertThat(keptBadge(saved("c", 3))).isEqualTo("On this phone")
    assertThat(keptBadge(null)).isNull()
  }
}

private val NOTHING_STORED = StoredPlaylists(emptyList(), emptyMap())
