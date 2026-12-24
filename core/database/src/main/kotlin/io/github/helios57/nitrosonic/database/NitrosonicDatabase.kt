package io.github.helios57.nitrosonic.database

import androidx.room.Database
import androidx.room.RoomDatabase
import io.github.helios57.nitrosonic.database.dao.AudiobookDao
import io.github.helios57.nitrosonic.database.dao.BookSettingsDao
import io.github.helios57.nitrosonic.database.dao.BookmarkDao
import io.github.helios57.nitrosonic.database.dao.BrowseDao
import io.github.helios57.nitrosonic.database.dao.ChapterDao
import io.github.helios57.nitrosonic.database.dao.LibraryDao
import io.github.helios57.nitrosonic.database.dao.MediaProgressDao
import io.github.helios57.nitrosonic.database.dao.OfflineDao
import io.github.helios57.nitrosonic.database.dao.PlaylistDao
import io.github.helios57.nitrosonic.database.dao.SongPlayDao
import io.github.helios57.nitrosonic.database.dao.SyncWatermarkDao
import io.github.helios57.nitrosonic.database.entity.AlbumEntity
import io.github.helios57.nitrosonic.database.entity.ArtistEntity
import io.github.helios57.nitrosonic.database.entity.BookSettingsEntity
import io.github.helios57.nitrosonic.database.entity.BookmarkEntity
import io.github.helios57.nitrosonic.database.entity.ChapterEntity
import io.github.helios57.nitrosonic.database.entity.ChapterScanEntity
import io.github.helios57.nitrosonic.database.entity.LibraryEntity
import io.github.helios57.nitrosonic.database.entity.MediaProgressEntity
import io.github.helios57.nitrosonic.database.entity.OfflinePlaylistEntity
import io.github.helios57.nitrosonic.database.entity.OfflinePlaylistSongEntity
import io.github.helios57.nitrosonic.database.entity.OfflineSongEntity
import io.github.helios57.nitrosonic.database.entity.PlaylistEntity
import io.github.helios57.nitrosonic.database.entity.PlaylistSongEntity
import io.github.helios57.nitrosonic.database.entity.SongEntity
import io.github.helios57.nitrosonic.database.entity.SongPlayEntity
import io.github.helios57.nitrosonic.database.entity.SyncWatermarkEntity

/**
 * Version 1 through Task 3; Task 4 took it to version 2 by adding `libraries`; Task 5 took it to
 * version 3 by adding the library mirror (`artists`, `albums`, `songs`), then to version 4 in its
 * own fix round 2 when the `artists` primary key changed shape *inside* v3 (N2-1): a bare
 * `fallbackToDestructiveMigration` does not rescue an identity-hash mismatch at an *unchanged*
 * version number — verified on-device, it throws `IllegalStateException: Room cannot verify the
 * data integrity` instead of dropping and recreating the tables — so any change to an already-
 * exported schema needs its own version bump even pre-release, not just a new table. Nothing has
 * shipped, so every task in this plan that adds or reshapes a table bumps `version` and updates
 * this list rather than writing a migration. `exportSchema = true` (with the schema directory
 * wired up by `nitrosonic.android.room`) is what makes the *first* post-release migration verifiable
 * — a migration test needs the previous schema JSON, and there is no way to recover one that was
 * never exported. Task 6 takes it to version 5 by adding `sync_watermark`, the sync engine's
 * single-row `lastScan` checkpoint. Plan 3 Task 11 takes it to version 6 by adding three nullable
 * `REAL` columns to `songs` -- the file's own ReplayGain, mirrored because the player needs it
 * before a track has ever been played and `media_progress` therefore cannot carry it.
 *
 * (The brief for that task said "version 4 -> 5". It was written before Task 6's `sync_watermark`
 * landed; master was already at 5. The number a version bump moves *from* is a measurement, not a
 * plan value -- read the file. Plan 4 Task 2 met the same thing again and this paragraph is why it
 * cost nothing: its brief said "schema 5", master was at 6, and the migration is named for the
 * measurement.)
 *
 * **Plan 4 Task 2 takes it to version 7 -- `book_settings`, `chapter_scans` and `chapters` -- and
 * is the first version bump in this project with a real [MIGRATION_6_7] behind it.**
 *
 * Version 8 adds one nullable column, `songs.path`, so the library can be browsed and shuffled by
 * folder without asking the server per directory. [MIGRATION_7_8] adds it and, unusually for a
 * migration, also deletes a row -- see its doc for why that is the load-bearing half.** Every earlier
 * step still relies on the escape hatch in `DataModule`, which is why that hatch is still there
 * and why removing it is not this task's to do; see `DESTRUCTIVE_MIGRATION_EXEMPTION.md` for the
 * list of what is still owed. From here on, a task that adds or reshapes a table writes a
 * `Migration` and commits the schema JSON alongside it -- there is now one to copy.
 *
 * Version 11 adds the folded `searchText` columns search compares against, filled by
 * [MIGRATION_10_11] itself, and `playlists` with `playlist_songs`, the stored copy of the server's
 * playlists.
 *
 * Version 12 adds `song_plays`; see [MIGRATION_11_12]. Version 13 adds `bookmarks`.
 */
@Database(
  entities = [
    MediaProgressEntity::class,
    LibraryEntity::class,
    ArtistEntity::class,
    AlbumEntity::class,
    SongEntity::class,
    SyncWatermarkEntity::class,
    BookSettingsEntity::class,
    ChapterScanEntity::class,
    ChapterEntity::class,
    OfflinePlaylistEntity::class,
    OfflinePlaylistSongEntity::class,
    OfflineSongEntity::class,
    PlaylistEntity::class,
    PlaylistSongEntity::class,
    SongPlayEntity::class,
    BookmarkEntity::class,
  ],
  version = 14,
  exportSchema = true,
)
abstract class NitrosonicDatabase : RoomDatabase() {

  abstract fun mediaProgressDao(): MediaProgressDao

  abstract fun libraryDao(): LibraryDao

  abstract fun browseDao(): BrowseDao

  abstract fun syncWatermarkDao(): SyncWatermarkDao

  abstract fun bookSettingsDao(): BookSettingsDao

  abstract fun chapterDao(): ChapterDao

  /**
   * Plan 4 Task 4. **Adds no entity, so it does not move [version]** -- every query on it reads
   * `albums`, `songs` and `libraries`, which Plan 2 Task 5 and Task 4 created. A DAO accessor is
   * not part of the schema Room hashes; adding one to an unchanged entity list leaves the exported
   * JSON byte-identical, which is why this arrived without a migration.
   */
  abstract fun audiobookDao(): AudiobookDao

  abstract fun offlineDao(): OfflineDao

  abstract fun playlistDao(): PlaylistDao

  abstract fun songPlayDao(): SongPlayDao

  abstract fun bookmarkDao(): BookmarkDao

  companion object {
    const val DATABASE_NAME = "nitrosonic.db"
  }
}
