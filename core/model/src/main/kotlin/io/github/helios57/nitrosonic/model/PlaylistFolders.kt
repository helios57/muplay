package io.github.helios57.nitrosonic.model

/** A folder of playlists. [path] is what the names of all of them begin with, without the last `/`. */
data class PlaylistFolder(val path: String, val name: String, val playlistCount: Int)

/** A playlist as one folder shows it: [name] is what is left of its name in there. */
data class PlaylistInFolder(val playlist: Playlist, val name: String)

/** What lies directly in one folder. */
data class PlaylistListing(val folders: List<PlaylistFolder>, val playlists: List<PlaylistInFolder>)

/**
 * Folders of playlists, read out of their names: `TKKG/185 - Der unsichtbare Dieb` lies in `TKKG`.
 *
 * Subsonic has no such thing as a folder of playlists, only one flat list of names. In the name a
 * folder is stored on the server without the server knowing, so every phone on the account sees the
 * same ones; another Subsonic app shows the whole name.
 *
 * **It takes two playlists to make a folder.** Somebody's one playlist called `AC/DC` is not a folder
 * `AC` with a `DC` in it.
 */
object PlaylistFolders {
  const val SEPARATOR = '/'

  /** What lies in [path], `""` being the top. Folders by name, playlists in the order given. */
  fun listing(playlists: List<Playlist>, path: String): PlaylistListing {
    val inside = playlists.mapNotNull { playlist ->
      val parts = parts(playlist.name)
      val above = if (path.isEmpty()) emptyList() else path.split(SEPARATOR)
      // A playlist called exactly like the folder is beside it and not in it.
      if (parts.size > above.size && parts.take(above.size) == above) {
        playlist to parts.drop(above.size)
      } else {
        null
      }
    }
    val folders = inside.filter { (_, rest) -> rest.size > 1 }
      .groupingBy { (_, rest) -> rest.first() }
      .eachCount()
      .filterValues { it > 1 }
    return PlaylistListing(
      folders = folders
        .map { (name, count) -> PlaylistFolder(if (path.isEmpty()) name else "$path$SEPARATOR$name", name, count) }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, PlaylistFolder::name)),
      playlists = inside
        .filterNot { (_, rest) -> rest.size > 1 && rest.first() in folders }
        .map { (playlist, rest) ->
          // As it is written while nothing was taken off it.
          PlaylistInFolder(playlist, if (path.isEmpty()) playlist.name else rest.joinToString("$SEPARATOR"))
        },
    )
  }

  /** `TKKG / 185` and `TKKG/185` are the same place, and a stray `/` at either end is nothing. */
  private fun parts(name: String): List<String> =
    name.split(SEPARATOR).map(String::trim).filter(String::isNotEmpty).ifEmpty { listOf(name) }
}
