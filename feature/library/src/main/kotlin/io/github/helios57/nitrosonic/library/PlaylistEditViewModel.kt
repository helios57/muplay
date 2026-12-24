package io.github.helios57.nitrosonic.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.helios57.nitrosonic.database.CredentialStore
import io.github.helios57.nitrosonic.database.PlaylistRepository
import io.github.helios57.nitrosonic.database.StoredPlaylists
import io.github.helios57.nitrosonic.database.SyncFailure
import io.github.helios57.nitrosonic.media.OfflineDownloads
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.Song
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** What changing playlists needs. Every one of these throws when the server does not do it. */
interface PlaylistEditSource {
  fun stored(): Flow<StoredPlaylists>
  suspend fun username(): String?
  suspend fun refresh()
  suspend fun create(name: String, songs: List<Song>)

  /** How many of [songs] were not in it already. */
  suspend fun add(playlist: Playlist, songs: List<Song>): Int
  suspend fun removeSong(playlist: Playlist, position: Int, song: Song)
  suspend fun rename(playlist: Playlist, name: String)
  suspend fun delete(playlist: Playlist)
}

/**
 * Everything that changes a playlist, for every screen that has a song on it.
 *
 * One for the whole app, beside its back stack: a song is added from an album, a folder, a search
 * and another playlist, and each of those with a sheet of its own would be four of them.
 */
@HiltViewModel
class PlaylistEditViewModel(private val source: PlaylistEditSource) : ViewModel() {

  @Inject
  constructor(
    playlistRepository: PlaylistRepository,
    credentialStore: CredentialStore,
    offlineDownloads: OfflineDownloads,
  ) : this(RepositoryPlaylistEditSource(playlistRepository, credentialStore, offlineDownloads))

  private val state = MutableStateFlow(PlaylistEditUiState())
  val uiState: StateFlow<PlaylistEditUiState> = state.asStateFlow()

  /** The playlists songs can be added to. */
  val playlists: Flow<List<Playlist>> = flow {
    val username = source.username()
    emitAll(source.stored().map { editable(it, username) })
  }

  private val said = Channel<String>(Channel.BUFFERED)

  /** What was done, or could not be, once each. */
  val messages: Flow<String> = said.receiveAsFlow()

  private val gone = Channel<String>(Channel.BUFFERED)

  /** The id of each playlist that was deleted here: its screen has nothing left to show. */
  val deleted: Flow<String> = gone.receiveAsFlow()

  fun askWhere(songs: List<Song>) {
    if (songs.isEmpty()) return
    ask(PlaylistQuestion.Which(songs))
    // Behind the list that is stored. If this fails, that list is what there is to choose from.
    viewModelScope.launch { attempt { source.refresh() } }
  }

  /** @param folder where it was asked for, which the name then begins with. See `PlaylistFolders`. */
  fun askNewName(songs: List<Song>, folder: String = "") = ask(PlaylistQuestion.NewName(songs, folder))

  fun askOtherName(playlist: Playlist) = ask(PlaylistQuestion.OtherName(playlist))

  fun askDelete(playlist: Playlist) = ask(PlaylistQuestion.Delete(playlist))

  /**
   * Closes the question. A dialog stays while the server has its answer, for the name in it. The
   * sheet cannot: a finger has pulled it off the screen by now, and one that is still asked would be
   * there without being seen, and take every tap. How that went is then said in a message.
   */
  fun dismiss() {
    val open = state.value
    if (!open.saving || open.question is PlaylistQuestion.Which) state.value = PlaylistEditUiState()
  }

  fun addTo(playlist: Playlist) = answer<PlaylistQuestion.Which> { question ->
    val added = source.add(playlist, question.songs)
    addedMessage(added, question.songs.size, playlist.name)
  }

  fun create(name: String) = answer<PlaylistQuestion.NewName> { question ->
    source.create(name.trim(), question.songs)
    createdMessage(name.trim())
  }

  fun rename(name: String) = answer<PlaylistQuestion.OtherName> { question ->
    source.rename(question.playlist, name.trim())
    renamedMessage(name.trim())
  }

  fun delete() = answer<PlaylistQuestion.Delete> { question ->
    source.delete(question.playlist)
    gone.send(question.playlist.id)
    deletedMessage(question.playlist.name)
  }

  /** Asks nothing first: it is behind a menu, and adding the song again undoes it. */
  fun removeSong(playlist: Playlist, position: Int, song: Song) {
    viewModelScope.launch {
      said.send(
        attempt { source.removeSong(playlist, position, song) }.fold(
          onSuccess = { removedMessage(song.title, playlist.name) },
          onFailure = ::notSaved,
        ),
      )
    }
  }

  private fun ask(question: PlaylistQuestion) {
    state.value = PlaylistEditUiState(question)
  }

  /**
   * Does what the open question of type [Q] was answered with, once: a second tap while the first
   * is with the server would make a second playlist.
   *
   * @param save returns what to say when it is done.
   */
  private inline fun <reified Q : PlaylistQuestion> answer(crossinline save: suspend (Q) -> String) {
    val asked = state.value
    val question = asked.question
    if (asked.saving || question !is Q) return
    val saving = PlaylistEditUiState(question, saving = true)
    state.value = saving
    viewModelScope.launch {
      attempt { save(question) }.fold(
        onSuccess = { message ->
          // Only its own question: another one may be open by now.
          state.compareAndSet(saving, PlaylistEditUiState())
          said.send(message)
        },
        onFailure = {
          val failed = PlaylistEditUiState(question, failure = notSaved(it))
          if (!state.compareAndSet(saving, failed)) said.send(notSaved(it))
        },
      )
    }
  }

  private fun notSaved(cause: Throwable): String = SyncFailure.of(cause).describe(PLAYLIST_NOT_SAVED_LABEL)
}

private class RepositoryPlaylistEditSource(
  private val playlists: PlaylistRepository,
  private val credentials: CredentialStore,
  private val downloads: OfflineDownloads,
) : PlaylistEditSource {
  override fun stored(): Flow<StoredPlaylists> = playlists.observe()

  override suspend fun username(): String? = credentials.load()?.username

  override suspend fun refresh() {
    playlists.refresh()
  }

  override suspend fun create(name: String, songs: List<Song>) {
    playlists.create(name, songs.map { it.id })
  }

  override suspend fun add(playlist: Playlist, songs: List<Song>): Int =
    playlists.add(playlist.id, songs.map { it.id }).also { downloads.resume() }

  override suspend fun removeSong(playlist: Playlist, position: Int, song: Song) {
    playlists.removeSong(playlist.id, position, song.id)
    downloads.resume()
  }

  override suspend fun rename(playlist: Playlist, name: String) = playlists.rename(playlist.id, name)

  /** With the copy on this phone: nothing would ever offer to remove that again. */
  override suspend fun delete(playlist: Playlist) {
    playlists.delete(playlist.id)
    downloads.remove(playlist.id)
  }
}
