package io.github.helios57.nitrosonic.library

import io.github.helios57.nitrosonic.database.StoredPlaylists
import io.github.helios57.nitrosonic.database.SyncFailure
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.MusicLibrary
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.PlaylistWithSongs
import io.github.helios57.nitrosonic.model.Song
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * [playlistsContent]: which playlists the chosen library leaves on screen.
 *
 * ### Why this decision is pure and lives here
 *
 * Subsonic will not answer it. `getPlaylists` **accepts `musicFolderId` and ignores it** -- measured
 * twice against the CI Navidrome, with one probe playlist per library: both came back for both ids
 * -- and no `getPlaylist` entry names a library either. So the scope of a playlist is *derived*,
 * from the libraries its own tracks are mirrored in, and `PlaylistRepository` does that derivation.
 * What is left over is the part a user actually sees, and it is a fold over a few values with no I/O
 * in it at all.
 *
 * ### The rule that matters is what an *unknown* scope does
 *
 * `StoredPlaylists.libraries` has nothing for a playlist it could not place -- one whose tracks the
 * mirror has never seen, or whose songs have not been read yet. Hiding those would make a filter
 * that silently deletes playlists from the user's own server, which is the worse failure of the two
 * available: a playlist shown under both libraries is a mild wrong, and a playlist shown under
 * neither is indistinguishable from the server having lost it.
 */
class PlaylistsContentTest {

  private val music = MusicLibrary(1, "Music", LibraryRole.MUSIC)
  private val books = MusicLibrary(2, "Audiobooks", LibraryRole.AUDIOBOOKS)

  private fun playlist(id: String) = Playlist(
    id = id,
    name = id,
    songCount = 2,
    durationSeconds = 400,
    owner = "admin",
    coverArtId = null,
  )

  private fun stored(vararg scopes: Pair<String, Set<Int>>) = StoredPlaylists(
    playlists = scopes.map { (id, _) -> playlist(id) },
    libraries = scopes.toMap(),
  )

  /** The list once the server has agreed with it. */
  private fun playlistsContent(stored: StoredPlaylists, filter: LibraryFilterState) =
    playlistsContent(stored, PlaylistsRefresh.Done(stored.playlists.size), filter)

  private fun filter(vararg libraries: MusicLibrary, selected: Int?) =
    LibraryFilterState(libraries.toList(), selected)

  @Test
  fun `only the playlists whose tracks live in the chosen library are shown`() {
    val stored = stored("road-trip" to setOf(1), "bedtime" to setOf(2))

    val state = playlistsContent(stored, filter(music, books, selected = 1))

    assertThat(state).isInstanceOf(PlaylistsUiState.Content::class.java)
    assertThat((state as PlaylistsUiState.Content).playlists.map { it.id })
      .containsExactly("road-trip")
  }

  @Test
  fun `the other library shows the other playlist, so the filter is not a constant`() {
    // The half that a `filter { true }` and a `filter { it.id == "road-trip" }` both pass on their
    // own. Asserted at two values of the selection, on one fixture, for that reason.
    val stored = stored("road-trip" to setOf(1), "bedtime" to setOf(2))

    val state = playlistsContent(stored, filter(music, books, selected = 2)) as PlaylistsUiState.Content

    assertThat(state.playlists.map { it.id }).containsExactly("bedtime")
  }

  @Test
  fun `a playlist that mixes libraries is shown under both of them`() {
    val stored = stored("mixtape" to setOf(1, 2))

    assertThat(shownIds(stored, selected = 1)).containsExactly("mixtape")
    assertThat(shownIds(stored, selected = 2)).containsExactly("mixtape")
  }

  @Test
  fun `a playlist whose scope is unknown is shown everywhere rather than hidden everywhere`() {
    // The load-bearing rule. Nothing there is the repository saying "I could not place this" -- the
    // mirror has never seen those tracks, or they have not been read yet -- and it is **not** a
    // playlist that belongs to no library. Hiding it would be a filter that deletes the user's own
    // playlists from their own server, with no message and no way to get them back.
    val stored = stored("from-another-client" to emptySet())

    assertThat(shownIds(stored, selected = 1)).containsExactly("from-another-client")
    assertThat(shownIds(stored, selected = 2)).containsExactly("from-another-client")
  }

  @Test
  fun `a server with one library filters nothing at all`() {
    // Most installs, and the case where the derivation is not merely unnecessary but wrong to
    // apply: with one library there is no second place a playlist could be, so a playlist the
    // mirror failed to place must not disappear because its set came back empty.
    val stored = stored("road-trip" to setOf(1), "orphan" to emptySet(), "elsewhere" to setOf(9))

    val state = playlistsContent(stored, filter(music, selected = 1)) as PlaylistsUiState.Content

    assertThat(state.playlists.map { it.id }).containsExactly("road-trip", "orphan", "elsewhere")
    assertThat(state.filter.offersChoice).isFalse()
  }

  @Test
  fun `before any library is known nothing is filtered`() {
    // A first run, before the first sync. There is no selection to filter by, and showing an empty
    // list would blame the user's server for this app not having synced yet.
    val stored = stored("road-trip" to setOf(1), "bedtime" to setOf(2))

    val state = playlistsContent(stored, LibraryFilterState.Unknown) as PlaylistsUiState.Content

    assertThat(state.playlists.map { it.id }).containsExactly("road-trip", "bedtime")
  }

  @Test
  fun `two libraries with none of them chosen yet filters nothing`() {
    // Distinct from `LibraryFilterState.Unknown` above, and reachable: the mirror has answered with
    // two libraries while `LibrarySelection` has not yet resolved one. Filtering on a null
    // selection is the arithmetic that would empty the screen at exactly that moment.
    val stored = stored("road-trip" to setOf(1), "bedtime" to setOf(2))

    val state = playlistsContent(stored, filter(music, books, selected = null)) as PlaylistsUiState.Content

    assertThat(state.playlists.map { it.id }).containsExactly("road-trip", "bedtime")
  }

  @Test
  fun `a playlist the derivation never mentioned is unplaced, not excluded`() {
    // The map is keyed by playlist id, so a playlist it has no key for at all is the same statement
    // as an empty set: "could not place it". Read as "belongs to no library" instead, a repository
    // that answered for three playlists out of four would silently drop the fourth.
    val stored = StoredPlaylists(
      playlists = listOf(playlist("road-trip"), playlist("unmentioned")),
      libraries = mapOf("road-trip" to setOf(1)),
    )

    assertThat(shownIds(stored, selected = 2)).containsExactly("unmentioned")
  }

  @Test
  fun `a server with no playlists says so, and says nothing about libraries`() {
    val state = playlistsContent(stored(), filter(music, books, selected = 1))

    assertThat((state as PlaylistsUiState.Content).emptyReason)
      .isEqualTo(PlaylistsEmptyReason.NoneAtAll)
  }

  @Test
  fun `playlists that all belong to the other library is a different sentence`() {
    // The distinction this enum exists for, and the reason it is not a boolean `isEmpty`. "No
    // playlists on the server yet" told to somebody who has four of them, because they are looking
    // at the audiobook library, is a lie about their server -- and it hides the one control that
    // fixes it, which is the chip row directly above.
    val stored = stored("road-trip" to setOf(1))

    val state = playlistsContent(stored, filter(music, books, selected = 2)) as PlaylistsUiState.Content

    assertThat(state.playlists).isEmpty()
    assertThat(state.emptyReason).isEqualTo(PlaylistsEmptyReason.NoneInThisLibrary)
  }

  @Test
  fun `a list with something on it has no empty reason at all`() {
    val stored = stored("road-trip" to setOf(1))

    val state = playlistsContent(stored, filter(music, books, selected = 1)) as PlaylistsUiState.Content

    assertThat(state.emptyReason).isNull()
  }

  @Test
  fun `the two empty states do not say the same thing`() {
    // Held here rather than at the call site: the failure mode is two `when` arms mapped to one
    // constant, which reads as correct and makes the enum above pointless.
    assertThat(PlaylistsEmptyReason.NoneAtAll.toMessage())
      .isNotEqualTo(PlaylistsEmptyReason.NoneInThisLibrary.toMessage())
    assertThat(PlaylistsEmptyReason.NoneInThisLibrary.toMessage()).isNotBlank()
  }

  // ---- What is stored, and how asking the server went --------------------------------------------

  private val everything = filter(music, selected = 1)
  private val away = PlaylistsRefresh.Failed(SyncFailure.Unreachable)

  @Test
  fun `the stored list is shown before the server has answered`() {
    // "The playlists always take very long to load": nothing was shown until the last request was in.
    val state = playlistsContent(stored("road-trip" to setOf(1)), PlaylistsRefresh.Running, everything)

    assertThat((state as PlaylistsUiState.Content).playlists.map { it.id }).containsExactly("road-trip")
    assertThat(state.outOfDate).isNull()
  }

  @Test
  fun `the stored list stays when the server cannot be reached, and says why it may be old`() {
    val state = playlistsContent(stored("road-trip" to setOf(1)), away, everything)

    assertThat((state as PlaylistsUiState.Content).playlists.map { it.id }).containsExactly("road-trip")
    assertThat(state.outOfDate).isEqualTo(SyncFailure.Unreachable)
    assertThat(state.showingKeptOnly).isFalse()
  }

  @Test
  fun `with nothing stored it is loading until the server has said something`() {
    assertThat(playlistsContent(stored(), PlaylistsRefresh.Running, everything))
      .isEqualTo(PlaylistsUiState.Loading)
    // Answered with three, and the database has not handed them out yet: not "no playlists".
    assertThat(playlistsContent(stored(), PlaylistsRefresh.Done(listed = 3), everything))
      .isEqualTo(PlaylistsUiState.Loading)
  }

  @Test
  fun `with nothing stored a failure is a failure, not an empty list`() {
    // That collapse is the defect `PlaylistsViewModel`'s own doc names.
    assertThat(playlistsContent(stored(), away, everything))
      .isEqualTo(PlaylistsUiState.Failed(SyncFailure.Unreachable))
  }

  @Test
  fun `asking again after a failure shows itself only where there is nothing else to show`() {
    val retrying = away.copy(retrying = true)
    assertThat(playlistsContent(stored(), retrying, everything)).isEqualTo(PlaylistsUiState.Loading)
    assertThat(playlistsContent(stored("road-trip" to setOf(1)), retrying, everything))
      .isEqualTo(playlistsContent(stored("road-trip" to setOf(1)), away, everything))

    val failed = PlaylistRefresh.Failed(SyncFailure.Unreachable, kept = null)
    assertThat(playlistContent(null, failed.copy(retrying = true))).isEqualTo(PlaylistUiState.Loading)
    assertThat(playlistContent(roadTrip, failed.copy(retrying = true)))
      .isEqualTo(playlistContent(roadTrip, failed))
  }

  private val roadTrip = PlaylistWithSongs(playlist("road-trip"), emptyList())

  /** As somebody who is not the owner sees it. Whose it is has a test of its own. */
  private fun playlistContent(stored: PlaylistWithSongs?, refresh: PlaylistRefresh) =
    playlistContent(stored, refresh, username = "somebody else")

  @Test
  fun `only its owner is offered to change a playlist, and nobody while the server is away`() {
    val theirs = PlaylistRefresh.Done
    fun canEdit(refresh: PlaylistRefresh, username: String?) =
      (playlistContent(roadTrip, refresh, username) as PlaylistUiState.Content).canEdit

    assertThat(canEdit(theirs, username = roadTrip.playlist.owner)).isTrue
    assertThat(canEdit(theirs, username = "somebody else")).isFalse
    val song = Song("s1", 1, "One", null, null, null, null, null, null, 60, "mp3", null)
    val kept = PlaylistRefresh.Failed(SyncFailure.Unreachable, PlaylistWithSongs(roadTrip.playlist, listOf(song)))
    assertThat(canEdit(kept, username = roadTrip.playlist.owner)).isFalse
  }

  @Test
  fun `a stored playlist is shown whatever the server says`() {
    assertThat(playlistContent(roadTrip, PlaylistRefresh.Running))
      .isEqualTo(PlaylistUiState.Content(roadTrip.playlist, emptyList()))
    assertThat(playlistContent(roadTrip, PlaylistRefresh.Done))
      .isEqualTo(PlaylistUiState.Content(roadTrip.playlist, emptyList()))
    assertThat(playlistContent(roadTrip, PlaylistRefresh.Failed(SyncFailure.Unreachable, kept = null)))
      .isEqualTo(
        PlaylistUiState.Content(roadTrip.playlist, emptyList(), outOfDate = SyncFailure.Unreachable),
      )
  }

  @Test
  fun `a playlist that is not stored is loading, then failed, and never empty`() {
    assertThat(playlistContent(null, PlaylistRefresh.Running)).isEqualTo(PlaylistUiState.Loading)
    assertThat(playlistContent(null, PlaylistRefresh.Done)).isEqualTo(PlaylistUiState.Loading)
    assertThat(playlistContent(null, PlaylistRefresh.Failed(SyncFailure.Unreachable, kept = null)))
      .isEqualTo(PlaylistUiState.Failed(SyncFailure.Unreachable))
  }

  @Test
  fun `with no connection a kept playlist shows the songs that can play`() {
    val song = Song("s1", 1, "One", null, null, null, null, null, null, 60, "mp3", null)
    val downloaded = PlaylistWithSongs(playlist("road-trip").copy(songCount = 1), listOf(song))

    val state = playlistContent(roadTrip, PlaylistRefresh.Failed(SyncFailure.Unreachable, downloaded))

    assertThat(state).isEqualTo(PlaylistUiState.Content(downloaded.playlist, listOf(song), fromKept = true))
  }

  @Test
  fun `a kept playlist nothing of which has arrived is not shown as an empty one`() {
    val nothingYet = PlaylistWithSongs(playlist("road-trip"), emptyList())
    val failed = PlaylistRefresh.Failed(SyncFailure.Unreachable, kept = nothingYet)

    assertThat(playlistContent(roadTrip, failed))
      .isEqualTo(PlaylistUiState.Content(roadTrip.playlist, roadTrip.songs, outOfDate = SyncFailure.Unreachable))
    assertThat(playlistContent(null, failed)).isEqualTo(PlaylistUiState.Failed(SyncFailure.Unreachable))
  }

  @Test
  fun `the playlist opened before this one is not drawn on this one's screen`() {
    val content = playlistContent(roadTrip, PlaylistRefresh.Done)

    assertThat(content.onScreenOf("road-trip")).isEqualTo(content)
    assertThat(content.onScreenOf("bedtime")).isEqualTo(PlaylistUiState.Loading)
    assertThat(PlaylistUiState.Failed(SyncFailure.Unreachable).onScreenOf("bedtime"))
      .isEqualTo(PlaylistUiState.Failed(SyncFailure.Unreachable))
  }

  @Test
  fun `the notice over an old list says no connection only when that is the reason`() {
    assertThat(outOfDateNotice(SyncFailure.Unreachable)).isEqualTo(OUT_OF_DATE_NOTICE)
    assertThat(outOfDateNotice(SyncFailure.SignInRejected(code = 40)))
      .contains("rejected your credentials")
  }

  @Test
  fun `the chips the screen draws come back with the content`() {
    // The screen needs the row and the list from one value, or a recomposition can draw a chip row
    // and a list from two different moments -- which is a filter that looks like it is lying.
    val state = playlistsContent(stored("road-trip" to setOf(1)), filter(music, books, selected = 1))

    val filter = (state as PlaylistsUiState.Content).filter
    assertThat(filter.libraries.map { it.name }).containsExactly("Music", "Audiobooks")
    assertThat(filter.selectedLibraryId).isEqualTo(1)
    assertThat(filter.offersChoice).isTrue()
  }

  private fun shownIds(stored: StoredPlaylists, selected: Int) =
    (playlistsContent(stored, filter(music, books, selected = selected)) as PlaylistsUiState.Content)
      .playlists.map { it.id }

  @Test
  fun `only a failure that means no connection counts as unreachable`() {
    // This decides whether a kept copy is offered instead of the error, so a refusal the server
    // actually answered -- a wrong password, a playlist not shared -- must never be read as "offline".
    assertThat(
      listOf(SyncFailure.Unreachable, SyncFailure.Unknown, SyncFailure.ServerError(status = 502))
        .map { it.isUnreachable() },
    ).containsOnly(true)
    assertThat(
      listOf(
        SyncFailure.SignInRejected(code = 40),
        SyncFailure.NotFound(detail = null),
        SyncFailure.CertificateInvalid,
      ).map { it.isUnreachable() },
    ).containsOnly(false)
  }
}
