package io.github.helios57.nitrosonic.library

import io.github.helios57.nitrosonic.database.StoredPlaylists
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.Song

/** What is being asked about the playlists, over whatever screen it was asked from. */
sealed interface PlaylistQuestion {

  /** Which playlist [songs] are added to. */
  data class Which(val songs: List<Song>) : PlaylistQuestion

  /** What a new playlist is called. It begins with [songs], which may be none. */
  data class NewName(val songs: List<Song>, val folder: String = "") : PlaylistQuestion

  /** What [playlist] is called from now on. */
  data class OtherName(val playlist: Playlist) : PlaylistQuestion

  /** Whether [playlist] is really to go. */
  data class Delete(val playlist: Playlist) : PlaylistQuestion
}

/**
 * @property question null for as long as nothing is asked, which is nearly always.
 * @property saving the answer is with the server.
 * @property failure why the last answer was not saved. The question stays open under it: a name
 *   somebody typed is not thrown away because the train was in a tunnel.
 */
data class PlaylistEditUiState(
  val question: PlaylistQuestion? = null,
  val saving: Boolean = false,
  val failure: String? = null,
)

/**
 * Whether [username] can change this playlist.
 *
 * The server's own word where it sends one. An older server does not, and lists other people's
 * public playlists beside the user's, so the owner is compared too -- in any case, as Navidrome
 * signs in "Ann" and "ann" as one person.
 */
internal fun Playlist.canEdit(username: String?): Boolean =
  !readOnly && (owner == null || owner.equals(username, ignoreCase = true))

internal fun editable(stored: StoredPlaylists, username: String?): List<Playlist> =
  stored.playlists.filter { it.canEdit(username) }

/** "Sunrise", or "12 songs": what the sheet says is being added. */
internal fun songsBeingAdded(songs: List<Song>): String =
  songs.singleOrNull()?.title ?: "${songs.size} songs"

/** @param added how many were not in the playlist already. */
internal fun addedMessage(added: Int, asked: Int, playlist: String): String = when {
  added == 0 -> "Already in $playlist"
  asked == 1 -> "Added to $playlist"
  added == 1 -> "Added 1 song to $playlist"
  else -> "Added $added songs to $playlist"
}

internal fun createdMessage(playlist: String): String = "Created $playlist"
internal fun renamedMessage(playlist: String): String = "Renamed to $playlist"
internal fun deletedMessage(playlist: String): String = "Deleted $playlist"
internal fun removedMessage(song: String, playlist: String): String = "Removed $song from $playlist"

internal const val PLAYLIST_NOT_SAVED_LABEL = "This could not be saved."
