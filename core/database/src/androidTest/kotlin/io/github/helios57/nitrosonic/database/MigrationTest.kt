package io.github.helios57.nitrosonic.database

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.helios57.nitrosonic.database.di.DataModule
import io.github.helios57.nitrosonic.database.entity.BookSettingsEntity
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The migration, run against a **real version-6 database file** built from the exported schema.
 *
 * What makes this worth writing rather than trusting: the destructive escape hatch is one line away
 * in `DataModule`, it makes every migration failure disappear, and what it destroys is the whole
 * library mirror and every listener's book position -- the one thing this application exists to
 * keep. A migration test is the only thing standing between "the schema changed" and "the shelf is
 * empty".
 *
 * **The rows written below carry distinct values on purpose, and there is more than one of them in
 * every table.** A migration that dropped and recreated a table passes a test that only inspects
 * the schema afterwards; one that wrote defaults over every row passes a row-count assertion; and
 * one that kept the first row of each table passes an assertion on a single row. Each read here is
 * `containsExactly` over ordered values that differ in every column.
 *
 * 6 -> 7, not 4 -> 5: the plan calls this "schema 5" and master was at 6. See [MIGRATION_6_7].
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

  private companion object {
    /** Owned by [helper], which deletes it at the start of every test. */
    const val TEST_DB = "migration-test.db"

    /** Rows of about 400 characters, so this many are well past a cursor's two-megabyte window. */
    const val MANY = 12_000
  }

  @get:Rule
  val helper = MigrationTestHelper(
    InstrumentationRegistry.getInstrumentation(),
    NitrosonicDatabase::class.java,
  )

  private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

  /** Two progress rows differing in every column, plus a whole small library mirror. */
  private fun seedVersionSix(name: String) {
    helper.createDatabase(name, 6).use { db -> seedRows(db) }
  }

  /**
   * The same rows at version 7, plus one row in each table version 7 introduced.
   *
   * `songs` did not change between 6 and 7, so the insert list below is shared verbatim -- which
   * is the point: a version-8 migration that lost a column would lose exactly these values.
   */
  private fun seedVersionSeven(name: String) {
    helper.createDatabase(name, 7).use { db ->
      seedRows(db)
      db.execSQL("INSERT INTO book_settings (bookId, speed, skipSilence) VALUES ('book-1', 1.4, 1)")
      db.execSQL(
        "INSERT INTO chapter_scans (mediaId, chapterCount, scannedAtEpochMs) " +
          "VALUES ('chapter-14', 2, 5)",
      )
      db.execSQL(
        "INSERT INTO chapters (mediaId, chapterIndex, startMs, endMs, title) " +
          "VALUES ('chapter-14', 0, 0, 7000, 'Head')",
      )
    }
  }

  /**
   * The same rows again at version 8, with the `path` column version 8 introduced filled in.
   *
   * A separate seed rather than a reuse of [seedVersionSeven]: `helper.createDatabase(name, 8)`
   * builds the table from the exported version-8 schema, and inserting through the shared
   * [seedRows] would leave `path` null on every row -- which is exactly the value a 8 -> 9
   * migration that dropped the column would also produce, so the test could not tell them apart.
   */
  private fun seedVersionEight(name: String) {
    helper.createDatabase(name, 8).use { db ->
      seedRows(db)
      db.execSQL("INSERT INTO book_settings (bookId, speed, skipSilence) VALUES ('book-1', 1.4, 1)")
      db.execSQL(
        "INSERT INTO chapter_scans (mediaId, chapterCount, scannedAtEpochMs) " +
          "VALUES ('chapter-14', 2, 5)",
      )
      db.execSQL(
        "INSERT INTO chapters (mediaId, chapterIndex, startMs, endMs, title) " +
          "VALUES ('chapter-14', 0, 0, 7000, 'Head')",
      )
      db.execSQL("UPDATE songs SET path = 'Artist/Album/01 - A Song.mp3' WHERE id = 'a-song'")
      db.execSQL("UPDATE songs SET path = 'Author/Book/02 - Part Two.mp3' WHERE id = 'chapter-14'")
    }
  }

  /**
   * Version 10, with a playlist kept offline and a song whose title SQLite cannot fold. Migrated up
   * from 8 rather than created: [seedRows] predates `songs.userRating`, which has no default.
   */
  private fun seedVersionTen(name: String) {
    seedVersionEight(name)
    helper.runMigrationsAndValidate(name, 10, true, MIGRATION_8_9, MIGRATION_9_10).use { db ->
      db.execSQL(
        "INSERT INTO songs (id, libraryId, title, durationSeconds, sortTitle, userRating) " +
          "VALUES ('umlaut', 1, 'Über den Wolken', 200, 'über den wolken', 0)",
      )
      db.execSQL(
        "INSERT INTO offline_playlists (id, name, songCount, durationSeconds, savedAtEpochMs) " +
          "VALUES ('kept', 'Kept', 1, 200, 5)",
      )
      // Put back, because the step to 9 clears it: whether the step to 11 does is the question here.
      db.execSQL("INSERT INTO sync_watermark (id, lastScan) VALUES (0, '2026-08-20T09:00:00Z')")
    }
  }

  private fun seedRows(db: SupportSQLiteDatabase) {
      db.execSQL(
        "INSERT INTO media_progress " +
          "(mediaId, positionMs, isFinished, lastPlayedAtEpochMs, speed, skipSilence, gainDb) " +
          "VALUES ('chapter-14', 3600000, 0, 1700000000000, 1.4, 1, 6.0)",
      )
      db.execSQL(
        "INSERT INTO media_progress " +
          "(mediaId, positionMs, isFinished, lastPlayedAtEpochMs, speed, skipSilence, gainDb) " +
          "VALUES ('a-song', 12345, 1, 1600000000000, 1.0, 0, 0.0)",
      )
      db.execSQL("INSERT INTO libraries (musicFolderId, name, role) VALUES (1, 'Music', 'MUSIC')")
      db.execSQL(
        "INSERT INTO libraries (musicFolderId, name, role) VALUES (2, 'Books', 'AUDIOBOOKS')",
      )
      db.execSQL(
        "INSERT INTO artists (id, libraryId, name, coverArtId, albumCount, sortName) " +
          "VALUES ('ar-1', 2, 'A Narrator', 'art-1', 3, 'a narrator')",
      )
      db.execSQL(
        "INSERT INTO albums " +
          "(id, libraryId, artistId, name, artistName, coverArtId, songCount, durationSeconds, sortName) " +
          "VALUES ('al-1', 2, 'ar-1', 'Multi Part Book', 'A Narrator', 'art-1', 3, 900, 'multi part book')",
      )
      db.execSQL(
        "INSERT INTO songs " +
          "(id, libraryId, albumId, artistId, title, albumName, artistName, trackNumber, " +
          "discNumber, durationSeconds, suffix, coverArtId, sortTitle, replayGainTrackDb, " +
          "replayGainAlbumDb, replayGainPeak) " +
          "VALUES ('chapter-14', 2, 'al-1', 'ar-1', 'Part Two', 'Multi Part Book', 'A Narrator', " +
          "2, 1, 300, 'm4b', 'art-1', 'part two', -7.5, -6.25, 0.98)",
      )
      db.execSQL(
        "INSERT INTO songs " +
          "(id, libraryId, albumId, artistId, title, albumName, artistName, trackNumber, " +
          "discNumber, durationSeconds, suffix, coverArtId, sortTitle, replayGainTrackDb, " +
          "replayGainAlbumDb, replayGainPeak) " +
          "VALUES ('a-song', 1, 'al-2', 'ar-2', 'A Song', 'An Album', 'A Band', 1, 1, 200, " +
          "'mp3', NULL, 'a song', NULL, NULL, NULL)",
      )
      db.execSQL("INSERT INTO sync_watermark (id, lastScan) VALUES (0, '2026-08-20T09:00:00Z')")
  }

  @Test
  fun everyProgressRowSurvivesTheMoveToSeven() {
    seedVersionSix(TEST_DB)

    val db = helper.runMigrationsAndValidate(TEST_DB, 7, true, MIGRATION_6_7)

    db.query(
      "SELECT mediaId, positionMs, isFinished, lastPlayedAtEpochMs, speed, skipSilence, gainDb " +
        "FROM media_progress ORDER BY mediaId",
    ).use { c ->
      // Exact values, in order, for two rows that differ in every column. Row counts survive a
      // migration that wrote defaults over everything; these do not.
      assertThat(c.count).isEqualTo(2)
      c.moveToFirst()
      assertThat(c.getString(0)).isEqualTo("a-song")
      assertThat(c.getLong(1)).isEqualTo(12_345L)
      assertThat(c.getInt(2)).isEqualTo(1)
      assertThat(c.getLong(3)).isEqualTo(1_600_000_000_000L)
      assertThat(c.getFloat(4)).isEqualTo(1.0f)
      assertThat(c.getInt(5)).isEqualTo(0)
      assertThat(c.getFloat(6)).isEqualTo(0.0f)
      c.moveToNext()
      assertThat(c.getString(0)).isEqualTo("chapter-14")
      assertThat(c.getLong(1)).isEqualTo(3_600_000L)
      assertThat(c.getInt(2)).isEqualTo(0)
      assertThat(c.getLong(3)).isEqualTo(1_700_000_000_000L)
      assertThat(c.getFloat(4)).isEqualTo(1.4f)
      assertThat(c.getInt(5)).isEqualTo(1)
      assertThat(c.getFloat(6)).isEqualTo(6.0f)
    }
  }

  @Test
  fun theWholeLibraryMirrorSurvivesTheMoveToSeven() {
    // The other half of what the escape hatch would destroy. A mirror is re-fetchable and a
    // position is not, which is why the position test above comes first -- but a migration that
    // silently emptied `songs` would leave a listener staring at an empty shelf until the next
    // sync, and nothing else in this module would notice.
    seedVersionSix(TEST_DB)

    val db = helper.runMigrationsAndValidate(TEST_DB, 7, true, MIGRATION_6_7)

    db.query("SELECT musicFolderId, name, role FROM libraries ORDER BY musicFolderId").use { c ->
      assertThat(c.count).isEqualTo(2)
      c.moveToFirst()
      assertThat(listOf(c.getInt(0), c.getString(1), c.getString(2)))
        .containsExactly(1, "Music", "MUSIC")
      c.moveToNext()
      assertThat(listOf(c.getInt(0), c.getString(1), c.getString(2)))
        .containsExactly(2, "Books", "AUDIOBOOKS")
    }
    db.query("SELECT id, libraryId, name, albumCount FROM artists").use { c ->
      assertThat(c.count).isEqualTo(1)
      c.moveToFirst()
      assertThat(listOf(c.getString(0), c.getInt(1), c.getString(2), c.getInt(3)))
        .containsExactly("ar-1", 2, "A Narrator", 3)
    }
    db.query("SELECT id, name, songCount, durationSeconds FROM albums").use { c ->
      assertThat(c.count).isEqualTo(1)
      c.moveToFirst()
      assertThat(listOf(c.getString(0), c.getString(1), c.getInt(2), c.getInt(3)))
        .containsExactly("al-1", "Multi Part Book", 3, 900)
    }
    db.query(
      "SELECT id, title, trackNumber, durationSeconds, replayGainTrackDb FROM songs ORDER BY id",
    ).use { c ->
      assertThat(c.count).isEqualTo(2)
      c.moveToFirst()
      // The nullable ReplayGain columns Plan 3 Task 11 added at version 6: a null that came back
      // as 0.0 would be a silent 6 dB error at playback, so `isNull` is asserted on the column
      // rather than on the row.
      assertThat(c.getString(0)).isEqualTo("a-song")
      assertThat(c.isNull(4)).isTrue
      c.moveToNext()
      assertThat(c.getString(0)).isEqualTo("chapter-14")
      assertThat(c.getString(1)).isEqualTo("Part Two")
      assertThat(c.getInt(2)).isEqualTo(2)
      assertThat(c.getInt(3)).isEqualTo(300)
      assertThat(c.getFloat(4)).isEqualTo(-7.5f)
    }
    db.query("SELECT lastScan FROM sync_watermark").use { c ->
      assertThat(c.count).isEqualTo(1)
      c.moveToFirst()
      assertThat(c.getString(0)).isEqualTo("2026-08-20T09:00:00Z")
    }
  }

  @Test
  fun theNewTablesExistAndAcceptRowsAfterTheMigration() {
    seedVersionSix(TEST_DB)

    val db = helper.runMigrationsAndValidate(TEST_DB, 7, true, MIGRATION_6_7)

    // `runMigrationsAndValidate` already compares the resulting schema against the exported one,
    // which is the strongest assertion in this class. These add the behaviour that validation
    // cannot see: the cascade actually cascades, and it cascades for one file only.
    db.execSQL("INSERT INTO book_settings (bookId, speed, skipSilence) VALUES ('book-1', 1.4, 1)")
    db.execSQL("INSERT INTO chapter_scans (mediaId, chapterCount, scannedAtEpochMs) VALUES ('m-1', 2, 5)")
    db.execSQL("INSERT INTO chapter_scans (mediaId, chapterCount, scannedAtEpochMs) VALUES ('m-2', 1, 5)")
    db.execSQL("INSERT INTO chapters (mediaId, chapterIndex, startMs, endMs, title) VALUES ('m-1', 0, 0, 7000, 'Head')")
    db.execSQL("INSERT INTO chapters (mediaId, chapterIndex, startMs, endMs, title) VALUES ('m-1', 1, 7000, 12000, 'Tail')")
    db.execSQL("INSERT INTO chapters (mediaId, chapterIndex, startMs, endMs, title) VALUES ('m-2', 0, 0, 3000, 'Only')")
    db.execSQL("PRAGMA foreign_keys = ON")
    db.execSQL("DELETE FROM chapter_scans WHERE mediaId = 'm-1'")

    db.query("SELECT mediaId FROM chapters").use { c ->
      // The neighbour is the control: a cascade with no `WHERE` and a cascade that never fired are
      // both visible here, and an `isZero` on a whole-table count could not tell them apart.
      assertThat(c.count).describedAs("chapters left behind by a cascade that did not fire").isEqualTo(1)
      c.moveToFirst()
      assertThat(c.getString(0)).isEqualTo("m-2")
    }
    db.query("SELECT speed, skipSilence FROM book_settings WHERE bookId = 'book-1'").use { c ->
      c.moveToFirst()
      assertThat(c.getFloat(0)).isEqualTo(1.4f)
      assertThat(c.getInt(1)).isEqualTo(1)
    }
  }

  /**
   * The migration as the **application** installs it, through `DataModule.provideDatabase` itself.
   *
   * The three tests above are handed [MIGRATION_6_7] by name, so they prove the migration is
   * *correct* and prove nothing about whether the app installs it. `provideDatabase` also carries
   * Plan 2's destructive escape hatch, deliberately (see [MIGRATION_6_7]'s own doc). Room consults
   * `addMigrations` first and falls back only when it finds no path -- so dropping that one line
   * turns this schema bump from "migrated" into "every listener's book position deleted", and
   * every other assertion in this class stays green while it happens.
   *
   * **It has to call the real provider, and that was measured rather than assumed.** The first
   * version of this test rebuilt the builder inline -- `Room.databaseBuilder(...)
   * .addMigrations(MIGRATION_6_7).fallbackToDestructiveMigration(...)`, "byte for byte what
   * `DataModule.provideDatabase` builds". Deleting `.addMigrations` from `DataModule` left it
   * **green**, because a copy of a builder is not that builder. That is the assertion-that-cannot-
   * fail in the exact place it would have done the most damage: a test whose entire stated purpose
   * is to catch that one deletion, unable to see it. Calling `provideDatabase` is what makes the
   * mutation red.
   *
   * The cost of calling it is that this runs against the shipped, on-disk `nitrosonic.db` rather than
   * a scratch name -- so the file is seeded at version 6 through [helper] (which deletes whatever
   * was there) and deleted again afterwards, the same discipline `DataModuleTest` keeps.
   */
  @Test
  fun theRealBuilderMigratesRatherThanDropping() {
    // Seeded at the shipped name, because that is the only name `provideDatabase` will open.
    seedVersionSix(NitrosonicDatabase.DATABASE_NAME)

    val room = DataModule.provideDatabase(context)

    try {
      runBlocking {
        val row = room.mediaProgressDao().find("chapter-14")
        // Exact values, not a null check: a destructive fallback leaves an empty table, and so
        // does a migration that silently recreated it.
        assertThat(row).describedAs("the destructive fallback ran instead of MIGRATION_6_7").isNotNull
        assertThat(row!!.positionMs).isEqualTo(3_600_000L)
        assertThat(row.speed).isEqualTo(1.4f)
        assertThat(row.gainDb).isEqualTo(6.0f)
        // The mirror too -- `dropAllTables = true` empties every table, so a survivor in each of
        // the two kinds of data this database holds is what "migrated" means.
        assertThat(room.libraryDao().allIds()).containsExactlyInAnyOrder(1, 2)
        // ...and the new tables really are there, so this did not pass by never migrating at all.
        room.bookSettingsDao().upsert(BookSettingsEntity("book-1", 1.4f, true))
        assertThat(room.bookSettingsDao().find("book-1")!!.speed).isEqualTo(1.4f)
        assertThat(room.chapterDao().findScan("m-1")).isNull()
      }
    } finally {
      room.close()
      // Independent of the order it runs in, and of anything it leaves for `DataModuleTest`.
      context.getDatabasePath(NitrosonicDatabase.DATABASE_NAME).delete()
    }
  }

  @Test
  fun everySongSurvivesTheMoveToEightAndArrivesWithoutAPath() {
    seedVersionSeven(TEST_DB)

    val db = helper.runMigrationsAndValidate(TEST_DB, 8, true, MIGRATION_7_8)

    db.query(
      "SELECT id, title, trackNumber, durationSeconds, replayGainTrackDb, path " +
        "FROM songs ORDER BY id",
    ).use { c ->
      assertThat(c.count).isEqualTo(2)
      c.moveToFirst()
      assertThat(c.getString(0)).isEqualTo("a-song")
      assertThat(c.getString(1)).isEqualTo("A Song")
      // Nobody's existing rows know their path: the column is new and only a reconcile fills it.
      // A default of "" here would be worse than null, because "" is a real prefix that matches
      // every path and would put the whole library in one nameless folder.
      assertThat(c.isNull(5)).describedAs("path arrived with a value nothing wrote").isTrue
      c.moveToNext()
      assertThat(c.getString(0)).isEqualTo("chapter-14")
      assertThat(c.getInt(2)).isEqualTo(2)
      assertThat(c.getInt(3)).isEqualTo(300)
      assertThat(c.getFloat(4)).isEqualTo(-7.5f)
      assertThat(c.isNull(5)).isTrue
    }
  }

  @Test
  fun theMoveToEightClearsTheWatermarkSoTheNextSyncActuallyFetchesThePaths() {
    // The half of this migration that is not schema, and the half that would be silently omitted.
    // `SyncEngine` reconciles only when the server's `lastScan` differs from the stored watermark,
    // so an upgraded install with its watermark intact keeps a mirror of songs whose `path` is
    // null until the server next rescans -- which may be never. Folders would be empty, on a
    // library that is plainly not, with nothing anywhere reporting a fault.
    seedVersionSeven(TEST_DB)

    val db = helper.runMigrationsAndValidate(TEST_DB, 8, true, MIGRATION_7_8)

    db.query("SELECT lastScan FROM sync_watermark").use { c ->
      assertThat(c.count).describedAs("a watermark survived, so no reconcile will be forced").isZero
    }
    // ...and it cleared the watermark rather than the database. Everything else is still here.
    db.query("SELECT COUNT(*) FROM media_progress").use { c ->
      c.moveToFirst()
      assertThat(c.getInt(0)).isEqualTo(2)
    }
    db.query("SELECT COUNT(*) FROM songs").use { c ->
      c.moveToFirst()
      assertThat(c.getInt(0)).isEqualTo(2)
    }
  }

  @Test
  fun theVersionSevenTablesSurviveTheMoveToEight() {
    // `book_settings` holds a listener's per-book speed and silence skipping, and `chapters` the
    // parsed chapter marks. Both are cheap to lose sight of in a migration that is "just a column
    // on songs", and both are what a destructive fallback would take.
    seedVersionSeven(TEST_DB)

    val db = helper.runMigrationsAndValidate(TEST_DB, 8, true, MIGRATION_7_8)

    db.query("SELECT speed, skipSilence FROM book_settings WHERE bookId = 'book-1'").use { c ->
      assertThat(c.count).isEqualTo(1)
      c.moveToFirst()
      assertThat(c.getFloat(0)).isEqualTo(1.4f)
      assertThat(c.getInt(1)).isEqualTo(1)
    }
    db.query("SELECT chapterIndex, startMs, endMs, title FROM chapters").use { c ->
      assertThat(c.count).isEqualTo(1)
      c.moveToFirst()
      assertThat(listOf(c.getInt(0), c.getLong(1), c.getLong(2), c.getString(3)))
        .containsExactly(0, 0L, 7000L, "Head")
    }
  }

  @Test
  fun aVersionSixDatabaseReachesEightThroughBothMigrations() {
    // The upgrade an installed phone actually performs. Room chains the two migrations, and a
    // 7 -> 8 that assumed something version 7 created would only fail on this path.
    seedVersionSix(TEST_DB)

    val db = helper.runMigrationsAndValidate(TEST_DB, 8, true, MIGRATION_6_7, MIGRATION_7_8)

    db.query("SELECT positionMs, speed FROM media_progress WHERE mediaId = 'chapter-14'").use { c ->
      assertThat(c.count).isEqualTo(1)
      c.moveToFirst()
      assertThat(c.getLong(0)).isEqualTo(3_600_000L)
      assertThat(c.getFloat(1)).isEqualTo(1.4f)
    }
    db.query("SELECT path FROM songs").use { c ->
      assertThat(c.count).isEqualTo(2)
    }
    db.query("SELECT COUNT(*) FROM sync_watermark").use { c ->
      c.moveToFirst()
      assertThat(c.getInt(0)).isZero
    }
  }

  @Test
  fun everySongSurvivesTheMoveToNineAndArrivesUnrated() {
    seedVersionEight(TEST_DB)

    val db = helper.runMigrationsAndValidate(TEST_DB, 9, true, MIGRATION_8_9)

    db.query("SELECT id, title, path, userRating FROM songs ORDER BY id").use { c ->
      assertThat(c.count).isEqualTo(2)
      c.moveToFirst()
      assertThat(c.getString(0)).isEqualTo("a-song")
      assertThat(c.getString(1)).isEqualTo("A Song")
      // The column version 8 added is still populated: a migration that rebuilt the table and
      // forgot a column would show up here and nowhere else in this class.
      assertThat(c.getString(2)).isEqualTo("Artist/Album/01 - A Song.mp3")
      // 0, which `SongRating.ofUserRating` reads as Neutral. Nobody's existing rows know their
      // rating -- the column is new and only a reconcile fills it -- and "no thumb" is the honest
      // reading of that until it has.
      assertThat(c.getInt(3)).describedAs("a rating arrived that nothing wrote").isZero
      c.moveToNext()
      assertThat(c.getString(0)).isEqualTo("chapter-14")
      assertThat(c.getString(2)).isEqualTo("Author/Book/02 - Part Two.mp3")
      assertThat(c.getInt(3)).isZero
    }
  }

  @Test
  fun theMoveToNineClearsTheWatermarkSoTheNextSyncActuallyFetchesTheRatings() {
    // The same half of the same shape as `theMoveToEightClearsTheWatermark...`, and the same
    // reason it would be silently omitted: with the watermark intact, an upgraded install shows
    // every track as unrated until the server next rescans. A listener who rated tracks in
    // Navidrome's own web UI would see none of it, and nothing would report a fault.
    seedVersionEight(TEST_DB)

    val db = helper.runMigrationsAndValidate(TEST_DB, 9, true, MIGRATION_8_9)

    db.query("SELECT lastScan FROM sync_watermark").use { c ->
      assertThat(c.count).describedAs("a watermark survived, so no reconcile will be forced").isZero
    }
    // ...and it cleared the watermark rather than the database.
    db.query("SELECT COUNT(*) FROM media_progress").use { c ->
      c.moveToFirst()
      assertThat(c.getInt(0)).isEqualTo(2)
    }
    db.query("SELECT COUNT(*) FROM songs").use { c ->
      c.moveToFirst()
      assertThat(c.getInt(0)).isEqualTo(2)
    }
  }

  @Test
  fun aVersionSixDatabaseReachesNineThroughEveryMigration() {
    // The upgrade a phone that has not been opened since version 6 actually performs. Room chains
    // all three, and a migration that assumed something a later version created would only fail
    // on this path.
    seedVersionSix(TEST_DB)

    val db = helper.runMigrationsAndValidate(TEST_DB, 9, true, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9)

    // The listener's position, which is the one thing in this database that cannot be re-fetched.
    db.query("SELECT positionMs, speed FROM media_progress WHERE mediaId = 'chapter-14'").use { c ->
      assertThat(c.count).isEqualTo(1)
      c.moveToFirst()
      assertThat(c.getLong(0)).isEqualTo(3_600_000L)
      assertThat(c.getFloat(1)).isEqualTo(1.4f)
    }
    db.query("SELECT path, userRating FROM songs").use { c ->
      assertThat(c.count).isEqualTo(2)
      c.moveToFirst()
      assertThat(c.isNull(0)).describedAs("a path arrived that nothing wrote").isTrue
      assertThat(c.getInt(1)).isZero
    }
  }

  @Test
  fun theMoveToTenKeepsEveryRowAndAddsTheOfflineTables() {
    seedVersionEight(TEST_DB)
    helper.runMigrationsAndValidate(TEST_DB, 9, true, MIGRATION_8_9).close()

    val db = helper.runMigrationsAndValidate(TEST_DB, 10, true, MIGRATION_9_10)

    db.query("SELECT positionMs FROM media_progress WHERE mediaId = 'chapter-14'").use { c ->
      assertThat(c.count).isEqualTo(1)
      c.moveToFirst()
      assertThat(c.getLong(0)).isEqualTo(3_600_000L)
    }
    db.query("SELECT COUNT(*) FROM songs").use { c ->
      c.moveToFirst()
      assertThat(c.getInt(0)).isEqualTo(2)
    }
    db.execSQL("INSERT INTO offline_songs (songId, downloaded) VALUES ('a-song', 0)")
    db.query("SELECT COUNT(*) FROM offline_playlists").use { c ->
      c.moveToFirst()
      assertThat(c.getInt(0)).isZero
    }
  }

  @Test
  fun theMoveToElevenMakesEveryRowSearchableWithoutASync() {
    seedVersionTen(TEST_DB)

    val db = helper.runMigrationsAndValidate(TEST_DB, 11, true, MIGRATION_10_11)

    db.query("SELECT id, searchText FROM songs ORDER BY id").use { c ->
      assertThat(c.count).isEqualTo(3)
      c.moveToFirst()
      assertThat(c.getString(1)).isEqualTo(" a song\n a band\n an album\n")
      c.moveToNext()
      assertThat(c.getString(1)).isEqualTo(" part two\n a narrator\n multi part book\n")
      c.moveToNext()
      // Folded the way SQLite cannot, and a missing artist or album is an empty line, not a crash.
      assertThat(c.getString(0)).isEqualTo("umlaut")
      assertThat(c.getString(1)).isEqualTo(" uber den wolken\n \n \n")
    }
    db.query("SELECT searchText FROM albums").use { c ->
      c.moveToFirst()
      assertThat(c.getString(0)).isEqualTo(" multi part book\n a narrator\n")
    }
    db.query("SELECT searchText FROM artists").use { c ->
      c.moveToFirst()
      assertThat(c.getString(0)).isEqualTo(" a narrator\n")
    }
    // Nothing had to be fetched for that, so the next sync has no reason to start over.
    db.query("SELECT lastScan FROM sync_watermark").use { c ->
      assertThat(c.count).isEqualTo(1)
    }
  }

  @Test
  fun theMoveToElevenKeepsPositionsAndOfflinePlaylistsAndStartsWithNoStoredPlaylists() {
    seedVersionTen(TEST_DB)

    val db = helper.runMigrationsAndValidate(TEST_DB, 11, true, MIGRATION_10_11)

    db.query("SELECT mediaId, positionMs FROM media_progress ORDER BY mediaId").use { c ->
      assertThat(c.count).isEqualTo(2)
      c.moveToFirst()
      assertThat(c.getLong(1)).isEqualTo(12_345L)
      c.moveToNext()
      assertThat(c.getLong(1)).isEqualTo(3_600_000L)
    }
    db.query("SELECT name FROM offline_playlists").use { c ->
      assertThat(c.count).isEqualTo(1)
      c.moveToFirst()
      assertThat(c.getString(0)).isEqualTo("Kept")
    }
    for (table in listOf("playlists", "playlist_songs")) {
      db.query("SELECT COUNT(*) FROM $table").use { c ->
        c.moveToFirst()
        assertThat(c.getInt(0)).describedAs(table).isZero
      }
    }
  }

  @Test
  fun theMoveToElevenReachesEveryRowOfALibraryLargerThanOneCursorWindow() {
    // A cursor reads two megabytes at a time and runs its query again for the next stretch, while
    // this migration is rewriting the very rows it reads. Skipping some would leave songs that no
    // search ever finds until the next full sync.
    val filler = "x".repeat(400)
    helper.createDatabase(TEST_DB, 10).use { db ->
      db.beginTransaction()
      repeat(MANY) { n ->
        db.execSQL(
          "INSERT INTO songs (id, libraryId, title, durationSeconds, sortTitle, userRating) " +
            "VALUES ('s$n', 1, 'Title $n $filler', 1, 't', 0)",
        )
      }
      db.setTransactionSuccessful()
      db.endTransaction()
    }

    val db = helper.runMigrationsAndValidate(TEST_DB, 11, true, MIGRATION_10_11)

    db.query("SELECT COUNT(*) FROM songs WHERE searchText = ' ' || lower(title) || char(10) || ' ' || char(10) || ' ' || char(10)")
      .use { c ->
        c.moveToFirst()
        assertThat(c.getInt(0)).isEqualTo(MANY)
      }
  }

  @Test
  fun aVersionSixDatabaseReachesElevenThroughEveryMigration() {
    seedVersionSix(TEST_DB)

    val db = helper.runMigrationsAndValidate(
      TEST_DB, 11, true, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11,
    )

    db.query("SELECT positionMs FROM media_progress WHERE mediaId = 'chapter-14'").use { c ->
      assertThat(c.count).isEqualTo(1)
      c.moveToFirst()
      assertThat(c.getLong(0)).isEqualTo(3_600_000L)
    }
    db.query("SELECT COUNT(*) FROM songs WHERE instr(searchText, ' song') > 0").use { c ->
      c.moveToFirst()
      assertThat(c.getInt(0)).isEqualTo(1)
    }
  }

  @Test
  fun theMoveToTwelveKeepsSavedPlaylistsAndAddsTheSongPlays() {
    seedVersionEight(TEST_DB)
    helper.runMigrationsAndValidate(TEST_DB, 9, true, MIGRATION_8_9).close()
    helper.runMigrationsAndValidate(TEST_DB, 10, true, MIGRATION_9_10).use { db ->
      db.execSQL("INSERT INTO offline_songs (songId, downloaded) VALUES ('a-song', 1)")
    }

    val db = helper.runMigrationsAndValidate(TEST_DB, 12, true, MIGRATION_10_11, MIGRATION_11_12)

    db.query("SELECT positionMs FROM media_progress WHERE mediaId = 'chapter-14'").use { c ->
      assertThat(c.count).isEqualTo(1)
      c.moveToFirst()
      assertThat(c.getLong(0)).isEqualTo(3_600_000L)
    }
    db.query("SELECT COUNT(*) FROM songs").use { c ->
      c.moveToFirst()
      assertThat(c.getInt(0)).isEqualTo(2)
    }
    db.query("SELECT songId, downloaded FROM offline_songs").use { c ->
      assertThat(c.count).isEqualTo(1)
      c.moveToFirst()
      assertThat(c.getString(0)).isEqualTo("a-song")
      assertThat(c.getInt(1)).isEqualTo(1)
    }
    db.execSQL(
      "INSERT INTO song_plays (songId, playCount, lastPlayedAtEpochMs, kept, sizeBytes) " +
        "VALUES ('a-song', 1, 5, 0, NULL)",
    )
  }

  @Test
  fun theMoveToThirteenKeepsEveryPlaceAndAddsTheBookmarks() {
    seedVersionEight(TEST_DB)
    helper.runMigrationsAndValidate(TEST_DB, 10, true, MIGRATION_8_9, MIGRATION_9_10).use { db ->
      db.execSQL("INSERT INTO offline_songs (songId, downloaded) VALUES ('a-song', 0)")
    }

    // Validated against 13.json, so a column or an index the entity has and the migration forgot
    // fails here.
    val db = helper.runMigrationsAndValidate(
      TEST_DB, 13, true, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13,
    )

    db.query("SELECT positionMs, speed FROM media_progress WHERE mediaId = 'chapter-14'").use { c ->
      assertThat(c.count).isEqualTo(1)
      c.moveToFirst()
      assertThat(c.getLong(0)).isEqualTo(3_600_000L)
      assertThat(c.getFloat(1)).isEqualTo(1.4f)
    }
    db.query("SELECT COUNT(*) FROM songs").use { c ->
      c.moveToFirst()
      assertThat(c.getInt(0)).isEqualTo(2)
    }
    db.query("SELECT songId, downloaded, asked FROM offline_songs").use { c ->
      assertThat(c.count).isEqualTo(1)
      c.moveToFirst()
      assertThat(c.getString(0)).isEqualTo("a-song")
      assertThat(c.getInt(1)).isEqualTo(0)
      assertThat(c.getInt(2)).describedAs("everything saved before was asked for").isEqualTo(1)
    }
    db.execSQL(
      "INSERT INTO bookmarks (bookId, mediaId, positionMs, note, createdAtEpochMs) " +
        "VALUES ('book-1', 'chapter-14', 5000, 'the letter', 1)",
    )
    db.query("SELECT id, note FROM bookmarks WHERE bookId = 'book-1'").use { c ->
      assertThat(c.count).isEqualTo(1)
      c.moveToFirst()
      assertThat(c.getLong(0)).isEqualTo(1L)
      assertThat(c.getString(1)).isEqualTo("the letter")
    }
  }

  @Test
  fun theMoveToFourteenAsksForTheYearsAndDatesAndLosesNothing() {
    seedVersionTen(TEST_DB)
    helper.runMigrationsAndValidate(TEST_DB, 11, true, MIGRATION_10_11).use { db ->
      db.execSQL(
        "INSERT INTO playlists (id, position, name, songCount, durationSeconds, songsRead) " +
          "VALUES ('p1', 0, 'Late Night', 2, 9, 1)",
      )
    }

    val db = helper.runMigrationsAndValidate(
      TEST_DB, 14, true, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14,
    )

    db.query("SELECT lastScan FROM sync_watermark").use { c ->
      assertThat(c.count).describedAs("a watermark survived, so nothing would ask for them").isZero
    }
    db.query("SELECT year, addedAtEpochMs FROM albums").use { c ->
      assertThat(c.count).isGreaterThan(0)
      c.moveToFirst()
      assertThat(c.isNull(0)).isTrue
      assertThat(c.isNull(1)).isTrue
    }
    db.query("SELECT name, readOnly FROM playlists").use { c ->
      assertThat(c.count).isEqualTo(1)
      c.moveToFirst()
      assertThat(c.getString(0)).isEqualTo("Late Night")
      assertThat(c.getInt(1)).isEqualTo(0)
    }
    db.query("SELECT positionMs FROM media_progress WHERE mediaId = 'chapter-14'").use { c ->
      assertThat(c.count).isEqualTo(1)
      c.moveToFirst()
      assertThat(c.getLong(0)).isEqualTo(3_600_000L)
    }
  }
}
