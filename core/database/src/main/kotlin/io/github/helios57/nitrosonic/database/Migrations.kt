package io.github.helios57.nitrosonic.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * The project's first migration, and the reason `exportSchema = true` has been on since Plan 2
 * Task 1.
 *
 * **Every statement below is copied verbatim out of
 * `core/database/schemas/io.github.helios57.nitrosonic.database.NitrosonicDatabase/7.json`**, with the generator's own
 * table-name placeholder replaced by the literal table name. That is not a stylistic preference:
 * Room verifies at open time that the database a migration produced is identical to the schema it
 * generated -- column order, type affinity, `NOT NULL`, defaults, index names, all of it -- and
 * reports any difference as `Migration didn't properly handle` with a diff that is genuinely hard
 * to read. SQL written from memory gets this wrong roughly always.
 *
 * (Measured for the record: the three `createSql` strings the generator emitted for version 7
 * matched the plan's hand-written literals character for character, including the space before
 * the closing parenthesis of the foreign key clause. That is a happy accident of a simple schema,
 * not a licence to skip the copy -- the next migration will alter a table rather than add three.)
 *
 * **6 -> 7, not 4 -> 5.** The plan calls this "schema 5"; master was already at 6 when this task
 * began, because Plan 2 Task 6 added `sync_watermark` and Plan 3 Task 11 added three ReplayGain
 * columns to `songs`. The number a migration is named for is a measurement -- see
 * [NitrosonicDatabase]'s own doc, which records the same correction being made a second time.
 *
 * An `@AutoMigration(from = 6, to = 7)` would also work here, and would be less code. It is
 * deliberately not used: an auto-migration is not reviewable, and this migration's job is to be
 * the one everyone reads before writing the second one.
 *
 * **This does not retire the escape hatch in `DataModule`.** Versions 1 through 6 still have no
 * `Migration` between them, so a device holding any of those still needs it; deleting the call
 * would turn "dropped" into `IllegalStateException: A migration from 2 to 7 was required but not
 * found`, which is not safer. `DESTRUCTIVE_MIGRATION_EXEMPTION.md` holds the list of what is still
 * owed, and `MigrationTest.theRealBuilderMigratesRatherThanDropping` is the test that proves the
 * builder consults this object *first* -- which is the entire reason a listener's positions
 * survive this bump.
 */
val MIGRATION_6_7 = object : Migration(6, 7) {
  override fun migrate(db: SupportSQLiteDatabase) {
    db.execSQL(
      "CREATE TABLE IF NOT EXISTS `book_settings` (" +
        "`bookId` TEXT NOT NULL, `speed` REAL NOT NULL, `skipSilence` INTEGER NOT NULL, " +
        "PRIMARY KEY(`bookId`))",
    )
    db.execSQL(
      "CREATE TABLE IF NOT EXISTS `chapter_scans` (" +
        "`mediaId` TEXT NOT NULL, `chapterCount` INTEGER NOT NULL, " +
        "`scannedAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`mediaId`))",
    )
    db.execSQL(
      "CREATE TABLE IF NOT EXISTS `chapters` (" +
        "`mediaId` TEXT NOT NULL, `chapterIndex` INTEGER NOT NULL, `startMs` INTEGER NOT NULL, " +
        "`endMs` INTEGER NOT NULL, `title` TEXT, PRIMARY KEY(`mediaId`, `chapterIndex`), " +
        "FOREIGN KEY(`mediaId`) REFERENCES `chapter_scans`(`mediaId`) " +
        "ON UPDATE NO ACTION ON DELETE CASCADE )",
    )
    db.execSQL("CREATE INDEX IF NOT EXISTS `index_chapters_mediaId` ON `chapters` (`mediaId`)")
  }
}

/**
 * 7 -> 8: `songs.path`, and a cleared sync watermark.
 *
 * The column is what folder browsing reads. The `DELETE` is what makes it arrive.
 *
 * `SyncEngine` reconciles only when the server's `lastScan` differs from the watermark this
 * database last stored, so an upgraded install would keep a mirror of songs whose `path` is null
 * until the server happened to rescan -- which on a settled library may be months, or never. The
 * Folders screen would be empty, the library plainly is not, and nothing anywhere would report a
 * fault. Deleting the watermark makes `SyncDecision.decide(stored = null, ...)` return `Reconcile`
 * on the very next poll, which is the one and only thing that fills the new column.
 *
 * That costs one full re-fetch of the mirror per install, once. The mirror is a cache of the
 * server and a reconcile deletes and re-inserts it wholesale anyway; nothing durable lives there.
 * In particular `media_progress` is a different table that no reconcile touches, so no listener's
 * book position is at risk here -- which is the question to ask of any migration in this file.
 *
 * The `ALTER TABLE` is *not* copied from a generated `createSql`, because there is no such string
 * for a column addition: SQLite's `ADD COLUMN` has no counterpart in a `CREATE TABLE`. What
 * [MIGRATION_6_7]'s doc demands instead is that the result validate against
 * `core/database/schemas/io.github.helios57.nitrosonic.database.NitrosonicDatabase/8.json`, and
 * `MigrationTest`'s `runMigrationsAndValidate` is what checks it. `TEXT` with no `NOT NULL` and no
 * default is what Room generates for a `String?` with a Kotlin default of null; a `DEFAULT ''`
 * here would validate *and* be wrong, because `""` is a prefix that matches every path.
 */
val MIGRATION_7_8 = object : Migration(7, 8) {
  override fun migrate(db: SupportSQLiteDatabase) {
    db.execSQL("ALTER TABLE `songs` ADD COLUMN `path` TEXT")
    db.execSQL("DELETE FROM `sync_watermark`")
  }
}

/**
 * 8 -> 9: `songs.userRating`, and a cleared sync watermark.
 *
 * The column is what the thumbs read. The `DELETE` is what makes it arrive, for exactly the reason
 * [MIGRATION_7_8] gives -- `SyncEngine` reconciles only when the server's `lastScan` differs from
 * the stored watermark, so on a settled library an upgraded install would show every track as
 * unrated until the server happened to rescan, which may be never. Ratings the listener set in
 * another client would simply be invisible, and nothing would report a fault.
 *
 * Measured before writing this, rather than assumed: Navidrome returns `userRating` inline on the
 * `song` children of `getAlbum`, so the ordinary reconcile fills this column with no extra request.
 * That is the whole reason a rating can live in the mirror at all.
 *
 * `INTEGER NOT NULL DEFAULT 0` is what Room generates for an `Int` with a Kotlin default of `0`,
 * and 0 is `SongRating.Neutral` -- so an existing row's pre-migration state and "no thumb" are the
 * same value, which is the honest reading until the reconcile the `DELETE` forces has run.
 *
 * As with every migration in this file: `media_progress` is a different table that no reconcile
 * touches, so no listener's book position is at risk here.
 */
val MIGRATION_8_9 = object : Migration(8, 9) {
  override fun migrate(db: SupportSQLiteDatabase) {
    db.execSQL("ALTER TABLE `songs` ADD COLUMN `userRating` INTEGER NOT NULL DEFAULT 0")
    db.execSQL("DELETE FROM `sync_watermark`")
  }
}

/**
 * Version 10 adds the three offline-playlist tables and touches nothing else -- the statements are
 * Room's own from `schemas/.../10.json`, so the validated schema is the one a fresh install gets.
 * New tables only: no row of any existing table, `media_progress` included, is read or written.
 */
val MIGRATION_9_10 = object : Migration(9, 10) {
  override fun migrate(db: SupportSQLiteDatabase) {
    db.execSQL(
      "CREATE TABLE IF NOT EXISTS `offline_playlists` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, " +
        "`songCount` INTEGER NOT NULL, `durationSeconds` INTEGER NOT NULL, `owner` TEXT, " +
        "`coverArtId` TEXT, `savedAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    )
    db.execSQL(
      "CREATE TABLE IF NOT EXISTS `offline_playlist_songs` (`playlistId` TEXT NOT NULL, " +
        "`position` INTEGER NOT NULL, `songId` TEXT NOT NULL, PRIMARY KEY(`playlistId`, `position`))",
    )
    db.execSQL(
      "CREATE INDEX IF NOT EXISTS `index_offline_playlist_songs_songId` " +
        "ON `offline_playlist_songs` (`songId`)",
    )
    db.execSQL(
      "CREATE TABLE IF NOT EXISTS `offline_songs` (`songId` TEXT NOT NULL, " +
        "`downloaded` INTEGER NOT NULL, PRIMARY KEY(`songId`))",
    )
  }
}

/**
 * 10 -> 11: a folded `searchText` on `songs`, `albums` and `artists`, and the two tables the
 * server's playlists are stored in.
 *
 * The three columns are filled **here**, row by row, rather than by clearing the sync watermark the
 * way [MIGRATION_7_8] had to. Everything they are made of is already in the row, so there is
 * nothing to ask the server for, and a search right after the update finds what is there. It cannot
 * be one `UPDATE`, because the folding is exactly what SQLite does not have -- see [SearchText].
 *
 * `playlists` and `playlist_songs` start empty and fill on the first refresh. The offline tables
 * and `media_progress` are not touched.
 */
val MIGRATION_10_11 = object : Migration(10, 11) {
  override fun migrate(db: SupportSQLiteDatabase) {
    fillSearchText(db, "songs", "title", "artistName", "albumName")
    fillSearchText(db, "albums", "name", "artistName")
    fillSearchText(db, "artists", "name")
    db.execSQL(
      "CREATE TABLE IF NOT EXISTS `playlists` (`id` TEXT NOT NULL, `position` INTEGER NOT NULL, " +
        "`name` TEXT NOT NULL, `songCount` INTEGER NOT NULL, `durationSeconds` INTEGER NOT NULL, " +
        "`owner` TEXT, `coverArtId` TEXT, `songsRead` INTEGER NOT NULL, `songsStamp` TEXT, " +
        "PRIMARY KEY(`id`))",
    )
    db.execSQL(
      "CREATE TABLE IF NOT EXISTS `playlist_songs` (`playlistId` TEXT NOT NULL, " +
        "`position` INTEGER NOT NULL, `songId` TEXT NOT NULL, `title` TEXT NOT NULL, " +
        "`albumId` TEXT, `albumName` TEXT, `artistId` TEXT, `artistName` TEXT, " +
        "`trackNumber` INTEGER, `discNumber` INTEGER, `durationSeconds` INTEGER NOT NULL, " +
        "`suffix` TEXT, `coverArtId` TEXT, `replayGainTrackDb` REAL, `replayGainAlbumDb` REAL, " +
        "`replayGainPeak` REAL, PRIMARY KEY(`playlistId`, `position`))",
    )
  }

  /** Adds the column to [table] and fills it from [columns], the row's own name first. */
  private fun fillSearchText(db: SupportSQLiteDatabase, table: String, vararg columns: String) {
    db.execSQL("ALTER TABLE `$table` ADD COLUMN `searchText` TEXT NOT NULL DEFAULT ''")
    db.compileStatement("UPDATE `$table` SET `searchText` = ? WHERE rowid = ?").use { update ->
      // `rowid`, because it is the one key all three tables share: `artists` has a two-column one.
      db.query("SELECT rowid, ${columns.joinToString()} FROM `$table` ORDER BY rowid").use { rows ->
        while (rows.moveToNext()) {
          val fields = Array(columns.size) { rows.getString(it + 1) }
          update.bindString(1, SearchText.of(*fields))
          update.bindLong(2, rows.getLong(0))
          update.executeUpdateDelete()
        }
      }
    }
  }
}

/**
 * Version 12 adds `song_plays`, the play counts behind keeping often-played songs on the phone. The
 * statement is Room's own from `schemas/.../12.json`. A new table only: it starts empty, because
 * nothing on the phone recorded what was played before, and no existing row is touched.
 */
val MIGRATION_11_12 = object : Migration(11, 12) {
  override fun migrate(db: SupportSQLiteDatabase) {
    db.execSQL(
      "CREATE TABLE IF NOT EXISTS `song_plays` (`songId` TEXT NOT NULL, " +
        "`playCount` INTEGER NOT NULL, `lastPlayedAtEpochMs` INTEGER NOT NULL, " +
        "`kept` INTEGER NOT NULL, `sizeBytes` INTEGER, PRIMARY KEY(`songId`))",
    )
  }
}

/**
 * Adds the `bookmarks` table, whose SQL is Room's own from `schemas/.../13.json`, and `asked` on
 * `offline_songs`: every song saved before this version was asked for by the listener.
 */
val MIGRATION_12_13 = object : Migration(12, 13) {
  override fun migrate(db: SupportSQLiteDatabase) {
    db.execSQL("ALTER TABLE `offline_songs` ADD COLUMN `asked` INTEGER NOT NULL DEFAULT 1")
    db.execSQL(
      "CREATE TABLE IF NOT EXISTS `bookmarks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
        "`bookId` TEXT NOT NULL, `mediaId` TEXT NOT NULL, `positionMs` INTEGER NOT NULL, " +
        "`note` TEXT NOT NULL, `createdAtEpochMs` INTEGER NOT NULL)",
    )
    db.execSQL("CREATE INDEX IF NOT EXISTS `index_bookmarks_bookId` ON `bookmarks` (`bookId`)")
  }
}

/**
 * 13 -> 14: `albums.year` and `albums.addedAtEpochMs`, which the album list is sorted by, and
 * `playlists.readOnly`.
 *
 * Only the server knows the first two, so the sync watermark is cleared for the reason
 * [MIGRATION_7_8] gives. That is one more full read of the library, and it writes the albums only:
 * nothing about a song has changed. The playlists are listed again on every visit to their tab.
 */
val MIGRATION_13_14 = object : Migration(13, 14) {
  override fun migrate(db: SupportSQLiteDatabase) {
    db.execSQL("ALTER TABLE `albums` ADD COLUMN `year` INTEGER")
    db.execSQL("ALTER TABLE `albums` ADD COLUMN `addedAtEpochMs` INTEGER")
    db.execSQL("ALTER TABLE `playlists` ADD COLUMN `readOnly` INTEGER NOT NULL DEFAULT 0")
    db.execSQL("DELETE FROM `sync_watermark`")
  }
}
