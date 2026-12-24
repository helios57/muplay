package io.github.helios57.nitrosonic.database

import io.github.helios57.nitrosonic.database.entity.PlaylistEntity
import io.github.helios57.nitrosonic.database.entity.PlaylistLibraryRow
import io.github.helios57.nitrosonic.database.entity.PlaylistSongEntity
import io.github.helios57.nitrosonic.database.entity.PlaylistSongRow
import io.github.helios57.nitrosonic.database.entity.PlaylistWithSongRows
import io.github.helios57.nitrosonic.database.entity.SongEntity
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.PlaylistWithSongs
import io.github.helios57.nitrosonic.model.Song

/** Playlists to stored rows and back. Pure for the reason [MirrorMapper] is. */
internal object PlaylistMapper {

  /** [listed] as rows, in the order the server gave them. */
  fun listing(listed: List<Playlist>): List<PlaylistEntity> = listed.mapIndexed { index, playlist ->
    entity(playlist).copy(position = index)
  }

  /** The row for a playlist whose songs have just been read, under [stamp]. */
  fun withSongsRead(playlist: Playlist, stamp: String?): PlaylistEntity =
    entity(playlist).copy(songsRead = true, songsStamp = stamp)

  private fun entity(playlist: Playlist) = PlaylistEntity(
    id = playlist.id,
    position = 0,
    name = playlist.name,
    songCount = playlist.songCount,
    durationSeconds = playlist.durationSeconds,
    owner = playlist.owner,
    coverArtId = playlist.coverArtId,
    readOnly = playlist.readOnly,
  )

  fun playlist(entity: PlaylistEntity): Playlist = Playlist(
    id = entity.id,
    name = entity.name,
    songCount = entity.songCount,
    durationSeconds = entity.durationSeconds,
    owner = entity.owner,
    coverArtId = entity.coverArtId,
    readOnly = entity.readOnly,
  )

  fun songs(playlistId: String, songs: List<Song>): List<PlaylistSongEntity> =
    songs.mapIndexed { index, song ->
      PlaylistSongEntity(
        playlistId = playlistId,
        position = index,
        songId = song.id,
        title = song.title,
        albumId = song.albumId,
        albumName = song.albumName,
        artistId = song.artistId,
        artistName = song.artistName,
        trackNumber = song.trackNumber,
        discNumber = song.discNumber,
        durationSeconds = song.durationSeconds,
        suffix = song.suffix,
        coverArtId = song.coverArtId,
        replayGainTrackDb = song.replayGain?.trackGainDb,
        replayGainAlbumDb = song.replayGain?.albumGainDb,
        replayGainPeak = song.replayGain?.peakAmplitude,
      )
    }

  fun playlistWithSongs(row: PlaylistWithSongRows, fallbackLibraryId: Int): PlaylistWithSongs =
    PlaylistWithSongs(
      playlist = playlist(row.playlist),
      songs = row.songs.sortedBy { it.entry.position }.map { song(it, fallbackLibraryId) },
    )

  /**
   * The mirror's own row where there is one, and the stored entry where there is not.
   *
   * Which library a song is in is the reason that matters: matched against the user's
   * `LibraryRole`, it is the **only** thing that tells this app a track is an audiobook -- so it
   * decides which player opens and whether a position is remembered -- and no playlist response
   * names one. An entry the mirror has never seen gets [fallbackLibraryId], the library being
   * browsed. That is a guess, and the better of the two on offer: the other is dropping a track the
   * server says is in the playlist.
   */
  private fun song(row: PlaylistSongRow, fallbackLibraryId: Int): Song =
    MirrorMapper.song(row.mirrored ?: row.entry.asMirrorRow(fallbackLibraryId))

  /** The row the next sync would give this entry, so that one mapping turns either into a [Song]. */
  private fun PlaylistSongEntity.asMirrorRow(libraryId: Int) = SongEntity(
    id = songId,
    libraryId = libraryId,
    albumId = albumId,
    artistId = artistId,
    title = title,
    albumName = albumName,
    artistName = artistName,
    trackNumber = trackNumber,
    discNumber = discNumber,
    durationSeconds = durationSeconds,
    suffix = suffix,
    coverArtId = coverArtId,
    sortTitle = title,
    replayGainTrackDb = replayGainTrackDb,
    replayGainAlbumDb = replayGainAlbumDb,
    replayGainPeak = replayGainPeak,
  )

  fun libraries(rows: List<PlaylistLibraryRow>): Map<String, Set<Int>> =
    rows.groupBy({ it.playlistId }, { it.libraryId }).mapValues { it.value.toSet() }

  /**
   * Which of [listed] have to be read again, given what is [stored]: those whose songs were never
   * read, and those the server has stamped differently since.
   *
   * No stamp at all is "changed", never "unchanged". The other reading would keep a server that
   * sends none on its first answer for good; this one costs it a read per refresh.
   */
  fun outdated(listed: List<Playlist>, stored: List<PlaylistEntity>): List<Playlist> {
    val stampOf = stored.filter { it.songsRead }.associate { it.id to it.songsStamp }
    return listed.filter { it.changed == null || stampOf[it.id] != it.changed }
  }
}
