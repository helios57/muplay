package io.github.helios57.nitrosonic.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.helios57.nitrosonic.database.CredentialStore
import io.github.helios57.nitrosonic.database.LibraryRepository
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.MusicLibrary
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import io.github.helios57.nitrosonic.network.SubsonicSource
import io.github.helios57.nitrosonic.network.SubsonicSourceFactory
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Drives first run: connect, store the credentials, then have the user tag every library.
 *
 * Constructor-injected, replacing the defaulted-lambda seam this class used to carry. That seam
 * existed because there was no DI graph to inject from; there is one now (Task 1's ruling), and
 * three real interfaces are both easier to fake and honest about what this class needs.
 *
 * [createSource] is a lambda rather than the `SubsonicSourceFactory` type directly so a test can
 * supply one without constructing credentials-shaped machinery; Hilt binds it from the real
 * factory in the constructor below.
 */
@HiltViewModel
class SetupViewModel(
  private val createSource: (SubsonicCredentials) -> SubsonicSource,
  private val credentials: SetupCredentialSink,
  private val libraries: SetupLibrarySink,
) : ViewModel() {

  @Inject
  constructor(
    sourceFactory: SubsonicSourceFactory,
    credentialStore: CredentialStore,
    libraryRepository: LibraryRepository,
  ) : this(
    createSource = { sourceFactory.create(it) },
    credentials = object : SetupCredentialSink {
      override suspend fun save(credentials: SubsonicCredentials) = credentialStore.save(credentials)
      override val stored = credentialStore.credentials.map { it != null }
    },
    libraries = object : SetupLibrarySink {
      override suspend fun refreshFromServer() = libraryRepository.refreshFromServer()
      override suspend fun setRole(musicFolderId: Int, role: LibraryRole) =
        libraryRepository.setRole(musicFolderId, role)
      override suspend fun current(): List<MusicLibrary> = libraryRepository.libraries.first()
    },
  )

  private val _uiState = MutableStateFlow<SetupUiState>(SetupUiState.Idle)
  val uiState: StateFlow<SetupUiState> = _uiState.asStateFlow()

  private var serverInfo: io.github.helios57.nitrosonic.model.ServerInfo? = null

  init {
    // **Start again when the credentials go.** This view model outlives any one visit to the
    // setup screen -- `NavDisplay` scopes `hiltViewModel()` to the activity -- so after a sign-out
    // it was still `Ready`, and `SetupScreen` leaves the moment it sees `Ready`: Settings -> Sign
    // out landed straight back on the old library, signed in as nobody. Only states that exist
    // *because* credentials were stored are reset; `Idle`, `Connecting` and a `Failure` the user
    // is reading are not about any stored account.
    viewModelScope.launch {
      credentials.stored.collect { stored ->
        val current = _uiState.value
        if (!stored && (current is SetupUiState.Ready || current is SetupUiState.Tagging)) {
          serverInfo = null
          _uiState.value = SetupUiState.Idle
        }
        if (stored && current is SetupUiState.Idle) askForMissingTags()
      }
    }
  }

  /**
   * Signed in already, and the server has a library without a tag -- one that was added there since.
   * The question is that one library, not the address, the name and the password all over again.
   */
  private suspend fun askForMissingTags() {
    if (libraries.current().none { it.role == LibraryRole.UNASSIGNED }) return
    val question = tagging(null)
    // Only over the empty form: the user may have pressed Connect while this was being read.
    _uiState.update { if (it is SetupUiState.Idle) question else it }
  }

  /**
   * Validates [serverUrl], connects, stores the credentials and lists the libraries for tagging.
   *
   * The order is load-bearing: the credentials are stored **before** the libraries are fetched,
   * because `LibraryRepository.refreshFromServer` reads them back out of the store — fetching
   * first would fail with `NotConfiguredException` on every first run.
   *
   * A [CancellationException] is rethrown rather than reported: cancelling the coroutine is not
   * the server saying anything, and must not flash an "unreachable" message nobody asked for.
   */
  fun connect(serverUrl: String, username: String, password: String) {
    val trimmedUrl = serverUrl.trim()
    val parsed = trimmedUrl.toHttpUrlOrNull()
    if (parsed == null) {
      _uiState.value = SetupUiState.Failure(SetupFailureReason.InvalidUrl)
      return
    }

    _uiState.value = SetupUiState.Connecting
    viewModelScope.launch {
      // The name too: a keyboard adds a space after a word it completed. The password is as typed.
      val entered = SubsonicCredentials(trimmedUrl, username.trim(), password)
      _uiState.value = try {
        val info = createSource(entered).ping()
        serverInfo = info
        credentials.save(entered)
        libraries.refreshFromServer()
        tagging(info)
      } catch (e: io.github.helios57.nitrosonic.network.SubsonicErrorException) {
        SetupUiState.Failure(SetupFailureReason.Rejected(code = e.code, detail = e.message))
      } catch (e: io.github.helios57.nitrosonic.network.SubsonicHttpException) {
        SetupUiState.Failure(SetupFailureReason.Rejected(code = e.status, detail = e.message))
      } catch (e: CancellationException) {
        throw e
      } catch (e: java.net.UnknownServiceException) {
        // Android's cleartext block. Before the generic clause below, because it *is* an
        // IOException and would otherwise render as "check the URL and your connection" for a URL
        // and a connection that are both fine. The host comes from what the user typed rather than
        // from `e.message`, which is a platform string this app does not control.
        SetupUiState.Failure(SetupFailureReason.CleartextForbidden(parsed.host))
      } catch (e: Exception) {
        SetupUiState.Failure(SetupFailureReason.Unreachable)
      }
    }
  }

  /**
   * Records the user's decision for one library. **Nothing here looks at the library's name** —
   * a name heuristic would be silently wrong for any non-English library, and its only symptom
   * would be audiobooks appearing in a music shuffle.
   */
  fun setRole(musicFolderId: Int, role: LibraryRole) {
    viewModelScope.launch {
      libraries.setRole(musicFolderId, role)
      if (_uiState.value is SetupUiState.Tagging) _uiState.value = tagging(serverInfo)
    }
  }

  /**
   * Leaves setup, but only once every library has a role.
   *
   * `current.isNotEmpty() &&` is not decorative: `current.none { UNASSIGNED }` is vacuously true
   * over an empty list, so without this guard a server reporting zero libraries would reach
   * [SetupUiState.Ready] the moment this is called -- the same emptiness trap [tagging]'s
   * `canContinue` guards against, and this predicate has to guard against it independently rather
   * than delegate to that one, because a caller could reach here without ever having read
   * `canContinue` at all (a retry path, a restored state, a test).
   */
  fun continueToLibrary() {
    viewModelScope.launch {
      val current = libraries.current()
      if (current.isNotEmpty() && current.none { it.role == LibraryRole.UNASSIGNED }) {
        _uiState.value = SetupUiState.Ready
      }
    }
  }

  private suspend fun tagging(info: io.github.helios57.nitrosonic.model.ServerInfo?): SetupUiState.Tagging {
    val current = libraries.current()
    return SetupUiState.Tagging(
      serverInfo = info,
      libraries = current,
      canContinue = current.isNotEmpty() && current.none { it.role == LibraryRole.UNASSIGNED },
    )
  }
}
