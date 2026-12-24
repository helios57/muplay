package io.github.helios57.nitrosonic.library

import io.github.helios57.nitrosonic.model.Album
import io.github.helios57.nitrosonic.model.Song

/** One artist's page. */
sealed interface ArtistUiState {

  data object Loading : ArtistUiState

  /** The library has nothing by this artist: gone from the server since the page was opened. */
  data object NotFound : ArtistUiState

  /**
   * @property albums the ones they made, the newest first.
   * @property appearsOn other people's albums with a song of theirs.
   * @property isBooks the library holds audiobooks: an album is a book then, and is opened as one,
   *   and there is nothing to shuffle.
   */
  data class Content(
    val libraryId: Int,
    val artistId: String,
    val name: String,
    val albums: List<Album>,
    val appearsOn: List<Album>,
    val isBooks: Boolean,
  ) : ArtistUiState
}

/** [name] is null for an artist the library does not know. */
internal fun artistContent(
  libraryId: Int,
  artistId: String,
  name: String?,
  albums: List<Album>,
  appearsOn: List<Album>,
  isBooks: Boolean,
): ArtistUiState = when {
  name == null || (albums.isEmpty() && appearsOn.isEmpty()) -> ArtistUiState.NotFound
  else -> ArtistUiState.Content(
    libraryId = libraryId,
    artistId = artistId,
    name = name,
    albums = newestFirst(albums),
    appearsOn = newestFirst(appearsOn),
    isBooks = isBooks,
  )
}

/** Stable, so albums of one year and those without any stay in the order of their names. */
private fun newestFirst(albums: List<Album>): List<Album> =
  albums.sortedByDescending { it.year ?: Int.MIN_VALUE }

/** [songs] in the order the page lists their albums in; within an album they are in order already. */
internal fun ArtistUiState.Content.inPageOrder(songs: List<Song>): List<Song> {
  val place = (albums + appearsOn).withIndex().associate { (index, album) -> album.id to index }
  return songs.sortedBy { place[it.albumId] ?: Int.MAX_VALUE }
}
