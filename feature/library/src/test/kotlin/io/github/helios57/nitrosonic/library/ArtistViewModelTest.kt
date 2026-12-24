package io.github.helios57.nitrosonic.library

import io.github.helios57.nitrosonic.model.Album
import io.github.helios57.nitrosonic.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** What an artist's page shows, and that all of its songs are played in the order it lists them. */
@OptIn(ExperimentalCoroutinesApi::class)
class ArtistViewModelTest {

  private fun album(id: String, year: Int? = null) =
    Album(id, 1, "Album $id", "abba", "Abba", null, 2, 400, year = year)

  private fun song(id: String, albumId: String?) =
    Song(id, 1, id, albumId, "Album", "abba", "Abba", 1, 1, 60, "mp3", null)

  /** Answers for (library 1, "abba") only, so that a swapped or fixed argument finds nothing. */
  private class FakeArtistSource : ArtistSource {
    var name: String? = "Abba"
    var nameGate: CompletableDeferred<Unit>? = null
    val albums = MutableStateFlow<List<Album>>(emptyList())
    val appearsOn = MutableStateFlow<List<Album>>(emptyList())
    var songs: List<Song> = emptyList()
    val books = MutableStateFlow(false)

    private fun known(libraryId: Int, artistId: String) = libraryId == 1 && artistId == "abba"

    override suspend fun name(libraryId: Int, artistId: String): String? {
      nameGate?.await()
      return name.takeIf { known(libraryId, artistId) }
    }

    override fun albums(libraryId: Int, artistId: String): Flow<List<Album>> =
      if (known(libraryId, artistId)) albums else flowOf(emptyList())

    override fun appearsOn(libraryId: Int, artistId: String): Flow<List<Album>> =
      if (known(libraryId, artistId)) appearsOn else flowOf(emptyList())

    override suspend fun songs(libraryId: Int, artistId: String): List<Song> =
      if (known(libraryId, artistId)) songs else emptyList()

    override fun isBooks(libraryId: Int): Flow<Boolean> = books

    override suspend fun coverArtUrl(coverArtId: String, sizePx: Int) = "cover:$coverArtId:$sizePx"

    /** What was done, with the ids it was done with. */
    val done = mutableListOf<Pair<String, List<String>>>()
    override suspend fun play(songs: List<Song>, startIndex: Int) {
      done += "play from $startIndex" to songs.map { it.id }
    }

    override suspend fun enqueue(songs: List<Song>) {
      done += "enqueue" to songs.map { it.id }
    }

    override suspend fun playNext(songs: List<Song>) {
      done += "play next" to songs.map { it.id }
    }
  }

  private val dispatcher = StandardTestDispatcher()

  @BeforeEach fun setUp() = Dispatchers.setMain(dispatcher)

  @AfterEach fun tearDown() = Dispatchers.resetMain()

  private fun TestScope.warm(source: FakeArtistSource): ArtistViewModel {
    val vm = ArtistViewModel(source)
    backgroundScope.launch { vm.uiState.collect {} }
    return vm
  }

  @Test
  fun `the page has the artist's albums, the newest first, and the ones they only appear on`() = runTest {
    val source = FakeArtistSource()
    source.albums.value = listOf(album("a"), album("b", 1974), album("c", 1980), album("d", 1974))
    source.appearsOn.value = listOf(album("x", 1990), album("y", 2001))
    val vm = warm(source)

    vm.open(1, "abba")
    advanceUntilIdle()

    val page = vm.uiState.value as ArtistUiState.Content
    assertThat(page.name).isEqualTo("Abba")
    // Of one year, and of none: by name, which is the order they arrive in.
    assertThat(page.albums.map { it.id }).containsExactly("c", "b", "d", "a")
    assertThat(page.appearsOn.map { it.id }).containsExactly("y", "x")
    assertThat(page.isBooks).isFalse
  }

  @Test
  fun `the writer of an audiobook is a page of books`() = runTest {
    val source = FakeArtistSource().apply { albums.value = listOf(album("a")); books.value = true }
    val vm = warm(source)

    vm.open(1, "abba")
    advanceUntilIdle()

    assertThat((vm.uiState.value as ArtistUiState.Content).isBooks).isTrue
  }

  @Test
  fun `an artist nobody knows, or with nothing left, is not found`() = runTest {
    val source = FakeArtistSource().apply { albums.value = listOf(album("a")) }
    val vm = warm(source)

    vm.open(1, "somebody")
    advanceUntilIdle()
    assertThat(vm.uiState.value).isEqualTo(ArtistUiState.NotFound)

    vm.open(1, "abba")
    advanceUntilIdle()
    assertThat(vm.uiState.value).isInstanceOf(ArtistUiState.Content::class.java)

    // A sync takes the last album away while the page is open.
    source.albums.value = emptyList()
    advanceUntilIdle()
    assertThat(vm.uiState.value).isEqualTo(ArtistUiState.NotFound)

    // One song on somebody else's album is something to show.
    source.appearsOn.value = listOf(album("x"))
    advanceUntilIdle()
    assertThat((vm.uiState.value as ArtistUiState.Content).appearsOn.map { it.id }).containsExactly("x")
  }

  @Test
  fun `while an artist is being read, the one before is not on the screen`() = runTest {
    val source = FakeArtistSource().apply { albums.value = listOf(album("a")) }
    val vm = warm(source)
    vm.open(1, "abba")
    advanceUntilIdle()

    source.nameGate = CompletableDeferred()
    vm.open(2, "abba")
    advanceUntilIdle()

    assertThat(vm.uiState.value).isEqualTo(ArtistUiState.Loading)
  }

  @Test
  fun `their songs play in the order of the page, and each button does its own thing`() = runTest {
    val source = FakeArtistSource().apply {
      albums.value = listOf(album("old", 1974), album("new", 1980))
      appearsOn.value = listOf(album("other", 2000))
      // As the database answers: album by album, but by name, and one of an album not on the page.
      songs = listOf(
        song("lost", null), song("n1", "new"), song("n2", "new"), song("o1", "old"), song("x1", "other"),
      )
    }
    val vm = warm(source)
    vm.open(1, "abba")
    advanceUntilIdle()
    val inOrder = listOf("n1", "n2", "o1", "x1", "lost")
    val handedOver = mutableListOf<List<String>>()

    vm.play()
    advanceUntilIdle()
    vm.playAllNext()
    advanceUntilIdle()
    vm.enqueueAll()
    advanceUntilIdle()
    vm.withAllSongs { songs -> handedOver += songs.map { it.id } }
    advanceUntilIdle()

    assertThat(source.done)
      .containsExactly("play from 0" to inOrder, "play next" to inOrder, "enqueue" to inOrder)
    assertThat(handedOver).containsExactly(inOrder)
  }

  @Test
  fun `a shuffle plays all of their songs, in another order`() = runTest {
    val source = FakeArtistSource().apply {
      albums.value = listOf(album("a"))
      songs = (1..60).map { song("s$it", "a") }
    }
    val vm = warm(source)
    vm.open(1, "abba")
    advanceUntilIdle()

    vm.shuffle()
    advanceUntilIdle()

    val (what, ids) = source.done.single()
    assertThat(what).isEqualTo("play from 0")
    assertThat(ids).containsExactlyInAnyOrderElementsOf(source.songs.map { it.id })
    assertThat(ids).isNotEqualTo(source.songs.map { it.id })
  }

  @Test
  fun `with no page there, and with no songs on it, nothing is played`() = runTest {
    val source = FakeArtistSource().apply { albums.value = listOf(album("a")) }
    val vm = warm(source)
    vm.play()
    advanceUntilIdle()
    vm.open(1, "abba")
    advanceUntilIdle()
    vm.play()
    advanceUntilIdle()

    assertThat(source.done).isEmpty()
  }

  @Test
  fun `a cover is asked for by its id and size`() = runTest {
    assertThat(ArtistViewModel(FakeArtistSource()).coverArtUrl("al-1", 96)).isEqualTo("cover:al-1:96")
  }
}
