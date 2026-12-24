package io.github.helios57.nitrosonic.library

import io.github.helios57.nitrosonic.database.OfflinePlaylist
import io.github.helios57.nitrosonic.database.StoredPlaylists
import io.github.helios57.nitrosonic.database.SyncFailure
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.PlaylistWithSongs
import io.github.helios57.nitrosonic.model.Song

/**
 * What the two playlist screens show, and the pure folds that decide it.
 *
 * Split out of `PlaylistViewModels.kt` when the library filter arrived, for the reason
 * [FolderUiState]'s own file gives: these are decisions a user reads back off the screen, and they
 * are worth holding to a unit test rather than to an emulator this repository regularly does not
 * have.
 */

/**
 * How asking the server for its playlists went, the last time it was asked.
 *
 * Beside the stored list rather than instead of it: the list is on the phone and is shown whatever
 * this says. What this decides is what to say about it, and what an empty one means.
 */
sealed interface PlaylistsRefresh {

  /** Asked for the first time, and not answered yet. */
  data object Running : PlaylistsRefresh

  /** The server answered, and listed this many. */
  data class Done(val listed: Int) : PlaylistsRefresh

  /**
   * The server could not be read. Never collapsed into "no playlists" -- see [playlistsContent].
   *
   * @property retrying it is being asked again. Over a list that changes nothing; on a screen with
   *   nothing on it but the error, it is what a tap on "Try again" is answered with.
   */
  data class Failed(val failure: SyncFailure, val retrying: Boolean = false) : PlaylistsRefresh
}

/** [PlaylistsRefresh], for the one playlist a [PlaylistViewModel] has open. */
sealed interface PlaylistRefresh {
  data object Running : PlaylistRefresh

  data object Done : PlaylistRefresh

  /**
   * @property kept the downloaded copy, when the server could not be reached and there is one.
   * @property retrying see [PlaylistsRefresh.Failed].
   */
  data class Failed(
    val failure: SyncFailure,
    val kept: PlaylistWithSongs?,
    val retrying: Boolean = false,
  ) : PlaylistRefresh
}

/** Why the playlist list has nothing on it. Null when it has something. */
enum class PlaylistsEmptyReason {

  /** The server really has no playlists. */
  NoneAtAll,

  /**
   * There are playlists, and none of them belongs to the library being browsed.
   *
   * Distinct from [NoneAtAll] because the sentences are not interchangeable: telling somebody with
   * four playlists that they have none is a false statement about their server, and it hides the
   * one control that fixes it -- the chip row directly above the message.
   */
  NoneInThisLibrary,
}

/** The playlist list. */
sealed interface PlaylistsUiState {
  data object Loading : PlaylistsUiState

  /**
   * @property playlists what to draw, already filtered to [filter]'s selection.
   * @property filter the chip row to draw above them, from the same value so that a recomposition
   *   cannot pair one moment's chips with another moment's list.
   */
  data class Content(
    val playlists: List<Playlist>,
    val filter: LibraryFilterState,
    val emptyReason: PlaylistsEmptyReason?,
    /** Playlists kept on this phone, by id, for the list's badge. */
    val kept: Map<String, OfflinePlaylist> = emptyMap(),
    /** The server could not be reached and this list is only what is kept on the phone. */
    val showingKeptOnly: Boolean = false,
    /** Why these are the playlists as they were last time, or null when the server just agreed. */
    val outOfDate: SyncFailure? = null,
  ) : PlaylistsUiState

  data class Failed(val failure: SyncFailure) : PlaylistsUiState
}

/** One playlist. */
sealed interface PlaylistUiState {
  data object Loading : PlaylistUiState
  data class Content(
    val playlist: Playlist,
    val songs: List<Song>,
    val offline: OfflineStatus = OfflineStatus.NotKept,
    /** The server could not be reached; these are only the songs downloaded to the phone. */
    val fromKept: Boolean = false,
    /** Why this is the playlist as it was last time, or null when the server just agreed. */
    val outOfDate: SyncFailure? = null,
    /** It can be renamed, deleted, and have songs taken out. See [canEdit]. */
    val canEdit: Boolean = false,
  ) : PlaylistUiState
  data class Failed(val failure: SyncFailure) : PlaylistUiState
}

/**
 * Folds the stored playlists, how refreshing them went and the chosen library into what the screen
 * renders.
 *
 * ### The stored list always wins
 *
 * If there is one it is shown: while the server is being asked, and when it cannot be. Waiting for
 * the server first is what made this screen slow, and hiding what is known because it could not be
 * confirmed is what made it useless without a connection. The other states are for a phone that
 * has nothing stored, and there **an unanswered or failed request is not "you have no playlists"**.
 * Only the server saying so is.
 *
 * ### Why the scope is derived rather than requested
 *
 * Subsonic has no library-scoped playlist call. `getPlaylists` **accepts `musicFolderId` and
 * ignores it** -- measured twice against the CI Navidrome with one probe playlist per library, and
 * both came back for both ids -- and no `getPlaylist` entry names a library either. So the only
 * honest answer available is `StoredPlaylists.libraries`: the libraries the playlist's own tracks
 * are mirrored in.
 *
 * ### An unknown scope is shown, not hidden
 *
 * A playlist whose tracks the mirror has never seen (added from another client since the last sync)
 * or whose songs have not been read yet has **no** entry there. Both available answers are wrong in
 * some case, and they are not equally wrong: showing it under both libraries is a mild
 * over-inclusion the user can see and ignore, while hiding it is a filter that silently deletes
 * playlists from the user's own server with no message and no way back.
 *
 * A one-library server filters nothing at all, for the same reason from the other side: there is no
 * second place a playlist could be, so applying the derivation could only ever remove a playlist
 * that failed to place.
 */
fun playlistsContent(
  stored: StoredPlaylists,
  refresh: PlaylistsRefresh,
  filter: LibraryFilterState,
  saved: List<OfflinePlaylist> = emptyList(),
): PlaylistsUiState {
  val failed = refresh as? PlaylistsRefresh.Failed
  // `Done(3)` over an empty list is the moment between the answer and the database handing it out.
  if (stored.playlists.isEmpty() && refresh != PlaylistsRefresh.Done(listed = 0)) {
    return if (failed == null) PlaylistsUiState.Loading else nothingStored(failed, saved)
  }

  val selected = filter.selectedLibraryId
  val visible = if (!filter.offersChoice || selected == null) {
    stored.playlists
  } else {
    stored.playlists.filter { playlist ->
      val scope = stored.libraries[playlist.id].orEmpty()
      scope.isEmpty() || selected in scope
    }
  }
  return PlaylistsUiState.Content(
    playlists = visible,
    filter = filter,
    kept = saved.associateBy { it.playlist.id },
    emptyReason = when {
      stored.playlists.isEmpty() -> PlaylistsEmptyReason.NoneAtAll
      visible.isEmpty() -> PlaylistsEmptyReason.NoneInThisLibrary
      else -> null
    },
    outOfDate = failed?.failure,
  )
}

/**
 * Only a failure to *reach* the server falls back to what is kept: a refusal (a rejected sign-in, a
 * removed account) is the listener's to fix, and an offline list would hide it.
 */
private fun nothingStored(failed: PlaylistsRefresh.Failed, saved: List<OfflinePlaylist>): PlaylistsUiState = when {
  saved.isNotEmpty() && failed.failure.isUnreachable() ->
    PlaylistsUiState.Content(
      playlists = saved.map { it.playlist },
      filter = LibraryFilterState.Unknown,
      emptyReason = null,
      kept = saved.associateBy { it.playlist.id },
      showingKeptOnly = true,
    )
  failed.retrying -> PlaylistsUiState.Loading
  else -> PlaylistsUiState.Failed(failed.failure)
}

/**
 * [playlistsContent] for one playlist: the stored copy whenever there is one.
 *
 * With one exception. A playlist kept on this phone whose server cannot be reached shows its
 * *downloaded* songs, because the others would not play. Once there are any, that is: an empty
 * list in place of the stored one says the playlist is empty. Nothing can be changed on that one:
 * there is no server to change it on, and its places are not the playlist's.
 *
 * @param username who is signed in, which decides whether the playlist is theirs to change.
 */
fun playlistContent(
  stored: PlaylistWithSongs?,
  refresh: PlaylistRefresh,
  username: String?,
): PlaylistUiState {
  val failed = refresh as? PlaylistRefresh.Failed
  return when {
    failed?.kept != null && failed.kept.songs.isNotEmpty() ->
      PlaylistUiState.Content(failed.kept.playlist, failed.kept.songs, fromKept = true)
    stored != null ->
      PlaylistUiState.Content(
        playlist = stored.playlist,
        songs = stored.songs,
        outOfDate = failed?.failure,
        canEdit = stored.playlist.canEdit(username),
      )
    failed != null && !failed.retrying -> PlaylistUiState.Failed(failed.failure)
    else -> PlaylistUiState.Loading
  }
}

/**
 * What to draw for the screen of [playlistId]. The view model outlives the screen, so until it has
 * been told of a new one it still holds the playlist opened before it.
 */
internal fun PlaylistUiState.onScreenOf(playlistId: String): PlaylistUiState =
  if (this is PlaylistUiState.Content && playlist.id != playlistId) PlaylistUiState.Loading else this

/** The quiet line over playlists the server could not be asked about, naming why. */
internal fun outOfDateNotice(failure: SyncFailure): String =
  if (failure.isUnreachable()) OUT_OF_DATE_NOTICE else failure.describe()

/** The sentence the list shows instead of rows, for each reason it can have none. */
internal fun PlaylistsEmptyReason.toMessage(): String = when (this) {
  PlaylistsEmptyReason.NoneAtAll -> NO_PLAYLISTS_LABEL
  PlaylistsEmptyReason.NoneInThisLibrary -> NO_PLAYLISTS_IN_LIBRARY_LABEL
}

/** A failure that means "no connection", as opposed to an answer the server gave. */
internal fun SyncFailure.isUnreachable(): Boolean =
  this == SyncFailure.Unreachable || this == SyncFailure.Unknown || this is SyncFailure.ServerError
