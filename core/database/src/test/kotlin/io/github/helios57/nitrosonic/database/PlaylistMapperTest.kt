package io.github.helios57.nitrosonic.database

import io.github.helios57.nitrosonic.database.entity.PlaylistLibraryRow
import io.github.helios57.nitrosonic.database.entity.PlaylistSongRow
import io.github.helios57.nitrosonic.database.entity.PlaylistWithSongRows
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.ReplayGain
import io.github.helios57.nitrosonic.model.Song
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class PlaylistMapperTest {

  // ---- What has to be read again ----------------------------------------------------------------

  @Test
  fun `a playlist that was never read is read, and one with the same stamp is not`() {
    val stored = listOf(PlaylistMapper.withSongsRead(playlist("same", "t1"), "t1"))

    val outdated = PlaylistMapper.outdated(listOf(playlist("same", "t1"), playlist("new", "t1")), stored)

    assertThat(outdated.map { it.id }).containsExactly("new")
  }

  @Test
  fun `a playlist the server stamped anew is read again`() {
    val stored = listOf(PlaylistMapper.withSongsRead(playlist("p", "t1"), "t1"))

    assertThat(PlaylistMapper.outdated(listOf(playlist("p", "t2")), stored)).hasSize(1)
  }

  @Test
  fun `a server that stamps nothing has every playlist read every time`() {
    // "Unknown" must never be read as "unchanged": that keeps the first answer for good, and
    // nothing on the screen would ever say so.
    val stored = listOf(PlaylistMapper.withSongsRead(playlist("p", null), null))

    assertThat(PlaylistMapper.outdated(listOf(playlist("p", null)), stored)).hasSize(1)
  }

  @Test
  fun `a playlist that is only listed so far still has to be read`() {
    // Its row exists and has no stamp of its own, which must not be compared as if it had one.
    val stored = PlaylistMapper.listing(listOf(playlist("p", "t1"))).map { it.copy(songsStamp = "t1") }

    assertThat(PlaylistMapper.outdated(listOf(playlist("p", "t1")), stored)).hasSize(1)
  }

  // ---- There and back ---------------------------------------------------------------------------

  @Test
  fun `a listing keeps the server's order and every field a row draws`() {
    val zebra = playlist("z", "t1").copy(
      name = "Zebra", songCount = 7, durationSeconds = 900, owner = "somebody", coverArtId = "c",
    )

    val rows = PlaylistMapper.listing(listOf(zebra, playlist("a", "t2")))

    assertThat(rows.map { it.id to it.position }).containsExactly("z" to 0, "a" to 1)
    assertThat(rows.map { it.songsRead }).containsOnly(false)
    // `changed` stays in the table: a server-side smart playlist gets a new one on every read, and
    // passing it on would redraw the list for a difference nobody can see.
    assertThat(PlaylistMapper.playlist(rows[0])).isEqualTo(zebra.copy(changed = null))
  }

  @Test
  fun `what the server does not let you change is still marked after a restart`() {
    // The page offers rename and delete from this mark alone, and it is read back from the phone.
    val rows = PlaylistMapper.listing(
      listOf(playlist("smart", "t1").copy(readOnly = true), playlist("mine", "t1")),
    )

    assertThat(rows.map { PlaylistMapper.playlist(it).readOnly }).containsExactly(true, false)
    assertThat(PlaylistMapper.withSongsRead(playlist("smart", "t1").copy(readOnly = true), "t1").readOnly)
      .isTrue()
  }

  @Test
  fun `songs come back in the playlist's order however the rows arrive, twice when they are in it twice`() {
    val entries = PlaylistMapper.songs("p", listOf(song("b"), song("a"), song("b")))

    val shuffled = listOf(entries[2], entries[0], entries[1]).map { PlaylistSongRow(it, null) }
    val read = PlaylistMapper.playlistWithSongs(rows(shuffled), fallbackLibraryId = 1)

    assertThat(read.songs.map { it.id }).containsExactly("b", "a", "b")
  }

  @Test
  fun `a song the mirror has never seen comes back whole, in the library being browsed`() {
    val fresh = song("fresh").copy(
      albumId = "al", albumName = "Album", artistId = "ar", artistName = "Artist", trackNumber = 3,
      discNumber = 2, durationSeconds = 211, suffix = "flac", coverArtId = "c",
      replayGain = ReplayGain(-6.5f, -5f, 0.9f),
    )
    val row = PlaylistSongRow(PlaylistMapper.songs("p", listOf(fresh)).single(), mirrored = null)

    val read = PlaylistMapper.playlistWithSongs(rows(listOf(row)), fallbackLibraryId = 4)

    assertThat(read.songs.single()).isEqualTo(fresh.copy(libraryId = 4))
  }

  @Test
  fun `a song the mirror knows is the mirror's, library and all`() {
    // The library is what makes a chapter open in the audiobook player and keep its position.
    val mirrored = MirrorMapper.songEntity(song("s").copy(libraryId = 2, title = "Chapter One"))
    val row = PlaylistSongRow(PlaylistMapper.songs("p", listOf(song("s"))).single(), mirrored)

    val read = PlaylistMapper.playlistWithSongs(rows(listOf(row)), fallbackLibraryId = 1).songs.single()

    assertThat(read.libraryId).isEqualTo(2)
    assertThat(read.title).isEqualTo("Chapter One")
  }

  @Test
  fun `a playlist is in every library it has a song in, and one with none has no entry`() {
    val libraries = PlaylistMapper.libraries(
      listOf(PlaylistLibraryRow("mixed", 1), PlaylistLibraryRow("mixed", 2), PlaylistLibraryRow("p", 1)),
    )

    assertThat(libraries).isEqualTo(mapOf("mixed" to setOf(1, 2), "p" to setOf(1)))
  }

  private fun rows(songs: List<PlaylistSongRow>) =
    PlaylistWithSongRows(PlaylistMapper.withSongsRead(playlist("p", "t1"), "t1"), songs)

  private fun playlist(id: String, changed: String?) = Playlist(
    id = id, name = id, songCount = 1, durationSeconds = 60, owner = null, coverArtId = null,
    changed = changed,
  )

  private fun song(id: String) = Song(
    id = id, libraryId = 0, albumId = null, artistId = null, title = id, albumName = null,
    artistName = null, trackNumber = null, discNumber = null, durationSeconds = 60, suffix = null,
    coverArtId = null,
  )
}
