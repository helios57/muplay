package io.github.helios57.nitrosonic.library

import io.github.helios57.nitrosonic.database.StoredPlaylists
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.Song
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Changing playlists: that an answer reaches the server once and as it was given, that what was
 * asked stays open when it did not, and that only one's own playlists are offered.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistEditViewModelTest {

  private fun song(id: String) =
    Song(id, 1, "Song $id", null, null, null, null, null, null, 60, "mp3", null)

  private fun playlist(id: String, owner: String? = "admin", readOnly: Boolean = false) =
    Playlist(id, "Playlist $id", 3, 200, owner, null, readOnly = readOnly)

  private class FakeSource : PlaylistEditSource {
    val stored = MutableStateFlow(StoredPlaylists(emptyList(), emptyMap()))
    override fun stored(): Flow<StoredPlaylists> = stored

    override suspend fun username(): String? = "admin"

    /** What reached the server, in words. */
    val done = mutableListOf<String>()

    /** What the server does with every one of them. */
    var answer: suspend () -> Unit = {}
    private suspend fun server(what: String) {
      done += what
      answer()
    }

    override suspend fun refresh() = server("refresh")

    override suspend fun create(name: String, songs: List<Song>) =
      server("create '$name' with ${songs.map { it.id }}")

    var notInItYet = 1
    override suspend fun add(playlist: Playlist, songs: List<Song>): Int {
      server("add ${songs.map { it.id }} to ${playlist.id}")
      return notInItYet
    }

    override suspend fun removeSong(playlist: Playlist, position: Int, song: Song) =
      server("remove ${song.id} at $position from ${playlist.id}")

    override suspend fun rename(playlist: Playlist, name: String) = server("rename ${playlist.id} '$name'")

    override suspend fun delete(playlist: Playlist) = server("delete ${playlist.id}")
  }

  private val dispatcher = StandardTestDispatcher()

  @BeforeEach fun setUp() = Dispatchers.setMain(dispatcher)

  @AfterEach fun tearDown() = Dispatchers.resetMain()

  /** Everything [flow] emits from here on. Collected eagerly: see CLAUDE.md on `backgroundScope`. */
  private fun TestScope.everythingFrom(flow: Flow<String>): List<String> {
    val emitted = mutableListOf<String>()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { flow.collect { emitted += it } }
    return emitted
  }

  private fun TestScope.saidBy(vm: PlaylistEditViewModel): List<String> = everythingFrom(vm.messages)

  private val nothingAsked = PlaylistEditUiState()

  @Test
  fun `songs are added to the playlist that was chosen, and the sheet closes on a word about it`() =
    runTest {
      val source = FakeSource()
      val vm = PlaylistEditViewModel(source)
      val said = saidBy(vm)
      vm.askWhere(listOf(song("a"), song("b")))
      advanceUntilIdle()
      assertThat(vm.uiState.value.question)
        .isEqualTo(PlaylistQuestion.Which(listOf(song("a"), song("b"))))
      // The list behind the sheet is brought up to date: somebody may have made one at the desk.
      assertThat(source.done).containsExactly("refresh")

      source.notInItYet = 2
      vm.addTo(playlist("p1"))
      advanceUntilIdle()

      assertThat(source.done).containsExactly("refresh", "add [a, b] to p1")
      assertThat(vm.uiState.value).isEqualTo(nothingAsked)
      assertThat(said).containsExactly("Added 2 songs to Playlist p1")
    }

  @Test
  fun `a new playlist is made of the songs it was asked for, under the name without its spaces`() =
    runTest {
      val source = FakeSource()
      val vm = PlaylistEditViewModel(source)
      val said = saidBy(vm)

      vm.askNewName(listOf(song("a")))
      vm.create("  Road trip ")
      advanceUntilIdle()

      assertThat(source.done).containsExactly("create 'Road trip' with [a]")
      assertThat(vm.uiState.value).isEqualTo(nothingAsked)
      assertThat(said).containsExactly("Created Road trip")
    }

  @Test
  fun `a playlist gets the name that was typed`() = runTest {
    val source = FakeSource()
    val vm = PlaylistEditViewModel(source)
    val said = saidBy(vm)

    vm.askOtherName(playlist("p1"))
    vm.rename(" Evenings ")
    advanceUntilIdle()

    assertThat(source.done).containsExactly("rename p1 'Evenings'")
    assertThat(said).containsExactly("Renamed to Evenings")
  }

  @Test
  fun `a deleted playlist's id is handed on, so that its page closes, and a failed one's is not`() =
    runTest {
      val source = FakeSource()
      val vm = PlaylistEditViewModel(source)
      val said = saidBy(vm)
      val deleted = everythingFrom(vm.deleted)

      source.answer = { throw IOException("no route") }
      vm.askDelete(playlist("p1"))
      vm.delete()
      advanceUntilIdle()
      assertThat(deleted).isEmpty()

      source.answer = {}
      vm.delete()
      advanceUntilIdle()

      assertThat(deleted).containsExactly("p1")
      assertThat(source.done).containsExactly("delete p1", "delete p1")
      assertThat(said).containsExactly("Deleted Playlist p1")
    }

  @Test
  fun `what the server did not do is said under the question, which stays open`() = runTest {
    val source = FakeSource().apply { answer = { throw IOException("no route") } }
    val vm = PlaylistEditViewModel(source)
    val said = saidBy(vm)

    vm.askNewName(emptyList())
    vm.create("Road trip")
    advanceUntilIdle()

    val state = vm.uiState.value
    assertThat(state.question).isEqualTo(PlaylistQuestion.NewName(emptyList()))
    assertThat(state.saving).isFalse
    assertThat(state.failure).isNotBlank
    assertThat(said).isEmpty()
  }

  @Test
  fun `a second tap while the first is with the server does nothing, and neither does closing`() =
    runTest {
      val server = CompletableDeferred<Unit>()
      val source = FakeSource().apply { answer = { server.await() } }
      val vm = PlaylistEditViewModel(source)

      vm.askNewName(emptyList())
      vm.create("Road trip")
      advanceUntilIdle()
      vm.create("Road trip")
      vm.dismiss()
      advanceUntilIdle()

      assertThat(vm.uiState.value.saving).isTrue
      assertThat(source.done).hasSize(1)
      server.complete(Unit)
      advanceUntilIdle()
      assertThat(vm.uiState.value).isEqualTo(nothingAsked)
    }

  @Test
  fun `the sheet can be pulled away while it saves, and how that went is said without it`() = runTest {
    for (fails in listOf(false, true)) {
      val server = CompletableDeferred<Unit>()
      val source = FakeSource()
      val vm = PlaylistEditViewModel(source)
      val said = saidBy(vm)
      vm.askWhere(listOf(song("a")))
      advanceUntilIdle()
      source.answer = { server.await() }

      vm.addTo(playlist("p1"))
      advanceUntilIdle()
      vm.dismiss()
      assertThat(vm.uiState.value).isEqualTo(nothingAsked)

      if (fails) server.completeExceptionally(IOException("no route")) else server.complete(Unit)
      advanceUntilIdle()
      assertThat(vm.uiState.value).describedAs("failed: $fails").isEqualTo(nothingAsked)
      assertThat(said.single()).startsWith(if (fails) "Could not reach the server" else "Added to")
    }
  }

  @Test
  fun `what was saved leaves a question alone that was asked since`() = runTest {
    val server = CompletableDeferred<Unit>()
    val source = FakeSource()
    val vm = PlaylistEditViewModel(source)
    vm.askWhere(listOf(song("a")))
    advanceUntilIdle()
    source.answer = { server.await() }

    vm.addTo(playlist("p1"))
    advanceUntilIdle()
    vm.askNewName(listOf(song("a")))
    server.complete(Unit)
    advanceUntilIdle()

    assertThat(vm.uiState.value).isEqualTo(PlaylistEditUiState(PlaylistQuestion.NewName(listOf(song("a")))))
  }

  @Test
  fun `an answer to another question than the open one does nothing`() = runTest {
    val source = FakeSource()
    val vm = PlaylistEditViewModel(source)

    vm.addTo(playlist("p1"))
    vm.create("Road trip")
    vm.askNewName(emptyList())
    vm.rename("Evenings")
    vm.delete()
    vm.addTo(playlist("p1"))
    advanceUntilIdle()

    assertThat(source.done).isEmpty()
    assertThat(vm.uiState.value).isEqualTo(PlaylistEditUiState(PlaylistQuestion.NewName(emptyList())))
  }

  @Test
  fun `closing a question forgets it, and no songs ask none`() = runTest {
    val source = FakeSource()
    val vm = PlaylistEditViewModel(source)

    vm.askDelete(playlist("p1"))
    vm.dismiss()
    assertThat(vm.uiState.value).isEqualTo(nothingAsked)

    vm.askWhere(emptyList())
    advanceUntilIdle()
    assertThat(vm.uiState.value).isEqualTo(nothingAsked)
    assertThat(source.done).isEmpty()
  }

  @Test
  fun `a list that cannot be brought up to date is still one to choose from`() = runTest {
    val source = FakeSource().apply { answer = { throw IOException("no route") } }
    val vm = PlaylistEditViewModel(source)

    vm.askWhere(listOf(song("a")))
    advanceUntilIdle()

    assertThat(vm.uiState.value).isEqualTo(PlaylistEditUiState(PlaylistQuestion.Which(listOf(song("a")))))
  }

  @Test
  fun `a song is taken out of its place at once, and either outcome is said`() = runTest {
    val source = FakeSource()
    val vm = PlaylistEditViewModel(source)
    val said = saidBy(vm)

    vm.removeSong(playlist("p1"), 4, song("a"))
    advanceUntilIdle()
    source.answer = { throw IOException("no route") }
    vm.removeSong(playlist("p1"), 0, song("b"))
    advanceUntilIdle()

    assertThat(source.done).containsExactly("remove a at 4 from p1", "remove b at 0 from p1")
    assertThat(said).hasSize(2)
    assertThat(said.first()).isEqualTo("Removed Song a from Playlist p1")
    assertThat(said.last()).doesNotContain("Removed")
  }

  @Test
  fun `only playlists that are theirs to change are offered`() = runTest {
    val source = FakeSource()
    source.stored.value = StoredPlaylists(
      playlists = listOf(
        playlist("mine"),
        playlist("mine too", owner = "Admin"),
        playlist("nobody's", owner = null),
        playlist("theirs", owner = "guest"),
        playlist("made by a rule", readOnly = true),
      ),
      libraries = emptyMap(),
    )

    assertThat(PlaylistEditViewModel(source).playlists.first().map { it.id })
      .containsExactly("mine", "mine too", "nobody's")
  }

  @Test
  fun `what was added is counted without the songs that were in it already`() {
    assertThat(addedMessage(added = 1, asked = 1, playlist = "Mix")).isEqualTo("Added to Mix")
    assertThat(addedMessage(added = 0, asked = 1, playlist = "Mix")).isEqualTo("Already in Mix")
    assertThat(addedMessage(added = 0, asked = 9, playlist = "Mix")).isEqualTo("Already in Mix")
    assertThat(addedMessage(added = 1, asked = 9, playlist = "Mix")).isEqualTo("Added 1 song to Mix")
    assertThat(addedMessage(added = 7, asked = 9, playlist = "Mix")).isEqualTo("Added 7 songs to Mix")
  }

  @Test
  fun `the sheet says which song it is about, or how many`() {
    assertThat(songsBeingAdded(listOf(song("a")))).isEqualTo("Song a")
    assertThat(songsBeingAdded(listOf(song("a"), song("b")))).isEqualTo("2 songs")
  }
}
