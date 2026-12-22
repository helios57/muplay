package io.github.helios57.muplay.database

import io.github.helios57.muplay.database.dao.AudiobookDao
import io.github.helios57.muplay.database.dao.BookSettingsDao
import io.github.helios57.muplay.database.dao.MediaProgressDao
import io.github.helios57.muplay.database.entity.AlbumEntity
import io.github.helios57.muplay.database.entity.BookSettingsEntity
import io.github.helios57.muplay.database.entity.MediaProgressEntity
import io.github.helios57.muplay.database.entity.SongEntity
import io.github.helios57.muplay.model.BookSettings
import io.github.helios57.muplay.model.BookSummary
import io.github.helios57.muplay.model.LibraryRole
import io.github.helios57.muplay.model.ResumePoint
import io.github.helios57.muplay.model.Song
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Everything the application knows about audiobooks, in one place.
 *
 * **A book is an album in a library the user tagged `AUDIOBOOKS`**, and its id is the album id.
 * That definition lives here and nowhere else; every other component asks rather than re-deriving,
 * because a second definition is how "is this an audiobook" ends up answered two different ways in
 * two different screens.
 *
 * A loose file with no album is its own book for settings and for position (see [bookIdOf]) but
 * has no shelf row, because the shelf is a list of albums. That is a stated limitation, not an
 * oversight; inventing synthetic albums for it would put a fake book on a real shelf.
 *
 * ### It is also the [Bookshelf] the browse tree reads
 *
 * Plan 5 Task 4 needed a shelf before this class existed and wrote `MirrorBookshelf` as an
 * explicitly temporary stand-in, recording that Plan 4 Task 4 owned deleting or reconciling it.
 * This class **is** that reconciliation: `MirrorBookshelf` and `BookProgress` are deleted, the
 * `Bookshelf` interface is kept exactly as it was, and `DataModule` binds this class to it. There
 * is one derivation of "where is the listener in this book" in the repository -- [BookSummaries] --
 * and `BrowseTreeRepository` and the bookshelf screen now read the same one.
 */
@Singleton
class AudiobookRepository @Inject constructor(
  private val audiobookDao: AudiobookDao,
  private val mediaProgressDao: MediaProgressDao,
  private val bookSettingsDao: BookSettingsDao,
  private val clock: Clock,
) : Bookshelf {

  /** [setSpeed] and [setSkipSilence] each read a row and write it back whole. One at a time. */
  private val settingsLock = Mutex()

  /**
   * The whole shelf, in shelf order, re-emitted whenever the mirror or `media_progress` changes.
   *
   * Three flows and not three reads: a position written by `ProgressWriter` five seconds into a
   * chapter has to move the row the listener is looking at, and a shelf that read once at
   * subscription would show the app's first second of life until the screen was left and
   * re-entered.
   *
   * **It can emit a transient inconsistent shelf, and that is measured rather than assumed.**
   * Room's invalidation tracker fires per *table*, so a `BrowseDao.replaceLibraryContents` that
   * rewrites `albums` and `songs` inside one transaction still reaches this `combine` as two
   * separate re-emissions -- and the first was observed on-device with a newly synced book present
   * and `durationMs = 0`, its songs query not yet re-run. It settles on the next emission, so a
   * screen collecting this Flow sees a flicker during a sync rather than a wrong shelf.
   * `AudiobookRepositoryTest.theShelfUpdatesWhenTheMirrorChanges` drains to the settled emission
   * and says so at the line. Removing the flicker means one `@Transaction`-scoped query with an
   * `@Relation` in place of the first two flows; it is not done here because nothing in this plan
   * renders the shelf yet, and Task 9 is where a flicker would first be visible.
   */
  fun bookshelf(): Flow<List<BookSummary>> = combine(
    booksWithFiles(),
    mediaProgressDao.observeAll(),
  ) { books, progress ->
    val progressById = progress.associateBy { it.mediaId }
    BookSummaries.order(
      books.map { (album, files) -> BookSummaries.summarise(album, files, progressById) },
    )
  }
    // A position is written every five seconds, for music too. Most of those writes change no row.
    .distinctUntilChanged()
    // The collector is a screen, so without this a large shelf was rebuilt on the main thread.
    .flowOn(Dispatchers.Default)

  /** Every book with its files. Apart from progress, so a tick does not regroup the library. */
  private fun booksWithFiles(): Flow<List<Pair<AlbumEntity, List<SongEntity>>>> = combine(
    audiobookDao.observeBookAlbums(LibraryRole.AUDIOBOOKS),
    audiobookDao.observeSongsInRole(LibraryRole.AUDIOBOOKS),
  ) { albums, songs ->
    val filesByBook = songs.groupBy { it.albumId ?: it.id }
    albums.map { album -> album to filesByBook[album.id].orEmpty() }
  }

  /**
   * The speed of every book that has one stored, by book id. The shelf's "time left" is in hours of
   * listening, and at 1.5x a six-hour book is four of them.
   */
  fun observeSpeeds(): Flow<Map<String, Float>> = bookSettingsDao.observeAll()
    .map { rows -> rows.associate { it.bookId to BookSettings.clampSpeed(it.speed) } }
    .distinctUntilChanged()

  /**
   * [Bookshelf]'s snapshot read, answered from [bookshelf] rather than by a second set of queries.
   *
   * Room's `Flow` queries emit their first value as soon as they are collected, so this is one
   * round trip and not a subscription left open -- and it is what keeps a car's Continue shelf and
   * the phone's bookshelf screen from being two derivations that disagree about one book.
   */
  override suspend fun books(): List<BookSummary> = bookshelf().first()

  /**
   * One book, or `null` when no audiobook library holds it.
   *
   * The album is looked up **first** and its absence is the `null`: an album row with no mirrored
   * files yet is a real state (a sync that has not reached its songs) and is still a book, whereas
   * a music album id must answer `null` however many files it has. `findBookAlbum` carries the
   * role guard that decides both.
   */
  override suspend fun book(bookId: String): BookSummary? {
    val album = audiobookDao.findBookAlbum(bookId, LibraryRole.AUDIOBOOKS) ?: return null
    val files = filesOf(bookId)
    return BookSummaries.summarise(album, files, progressFor(files.map { it.id }))
  }

  /** The book's files, in play order, as domain models. */
  override suspend fun files(bookId: String): List<Song> =
    BookSummaries.playOrder(filesOf(bookId)).map(MirrorMapper::song)

  /**
   * The **file** the listener was in, and nothing else -- [Bookshelf]'s narrowest method, kept
   * narrow on purpose so a browse tree cannot see a position it might be tempted to seek with.
   */
  override suspend fun resumeFileId(bookId: String): String? = resumePoint(bookId)?.mediaId

  /**
   * Which file the listener was in and how far into that file, or `null` for a book nothing has
   * been written for.
   *
   * The position here is **inside one file**, not inside the book, and it is not a resume
   * position: the smart rewind has not been applied and `ResumePolicy` is the only thing allowed
   * to decide the second playback starts at.
   */
  suspend fun resumePoint(bookId: String): ResumePoint? {
    val files = filesOf(bookId)
    return BookSummaries.resumePoint(files, progressFor(files.map { it.id }))
  }

  suspend fun settings(bookId: String): BookSettings =
    bookSettingsDao.find(bookId).toSettings(bookId)

  fun observeSettings(bookId: String): Flow<BookSettings> =
    bookSettingsDao.observe(bookId).map { it.toSettings(bookId) }

  /**
   * Read-modify-write, and that is the whole point.
   *
   * Plan 3 Task 8 named this trap on `media_progress`: a writer that constructs a fresh entity
   * resets a listener's other setting every time it runs. It exists identically one table over --
   * a `setSpeed` that wrote `BookSettingsEntity(bookId, speed, skipSilence = false)` would turn
   * silence skipping off every time the listener touched the speed control, and nothing would
   * report it.
   */
  suspend fun setSpeed(bookId: String, speed: Float) = settingsLock.withLock {
    val existing = bookSettingsDao.find(bookId)
    bookSettingsDao.upsert(
      BookSettingsEntity(
        bookId = bookId,
        speed = BookSettings.clampSpeed(speed),
        skipSilence = existing?.skipSilence ?: false,
      ),
    )
  }

  /** The same read-modify-write, from the other side; see [setSpeed]. */
  suspend fun setSkipSilence(bookId: String, enabled: Boolean) = settingsLock.withLock {
    val existing = bookSettingsDao.find(bookId)
    bookSettingsDao.upsert(
      BookSettingsEntity(
        bookId = bookId,
        speed = BookSettings.clampSpeed(existing?.speed ?: BookSettings.DEFAULT_SPEED),
        skipSilence = enabled,
      ),
    )
  }

  /**
   * "Start from the beginning", expressed as **removing** progress rather than as setting a
   * position to zero.
   *
   * The seam (Plan 3 Task 8) makes a caller-chosen position unreachable, correctly, so this is the
   * only honest way to say it -- and it is the better state anyway: there is no position, rather
   * than a position that happens to be zero next to a `lastPlayedAt` claiming the listener was
   * there. It also un-finishes a finished book, which is the behaviour Plan 3 deferred to "the
   * plan that has a UI to express it".
   *
   * The ids cleared are the **files'**, never the book's. A `clear(listOf(bookId))` looks right,
   * deletes nothing for a multi-file book, and is invisible on a single-file one.
   */
  suspend fun restart(bookId: String) =
    fileIds(bookId).chunked(MAX_IDS_PER_QUERY).forEach { mediaProgressDao.clear(it) }

  /** Every file of the book, for a caller that has to keep the player off their rows. */
  suspend fun fileIds(bookId: String): List<String> = filesOf(bookId).map { it.id }

  /**
   * Mark a book finished by hand, **keeping the listener's place**.
   *
   * Only the last file's flag decides whether a book is finished ([BookFinish]), so only that row
   * is written, and its position is left alone. This used to write every file's duration over its
   * position: one wrong tap on a sixty-hour book lost the place for good, and "Mark as not
   * finished" could only offer the first or the last page.
   *
   * The columns this plan does not own -- `speed`, `skipSilence`, `gainDb` -- are read back and
   * preserved rather than defaulted, which is the same discipline `ProgressWriter` applies, for
   * the same reason: `gainDb` is Plan 3 Task 11's measured ReplayGain and re-deriving it is not
   * this class's business.
   */
  suspend fun markFinished(bookId: String) {
    val last = BookSummaries.playOrder(filesOf(bookId)).lastOrNull() ?: return
    val row = mediaProgressDao.find(last.id)
    mediaProgressDao.upsert(
      MediaProgressEntity(
        mediaId = last.id,
        positionMs = row?.positionMs ?: 0L,
        isFinished = true,
        lastPlayedAtEpochMs = clock.millis(),
        speed = row?.speed ?: BookSettings.DEFAULT_SPEED,
        skipSilence = row?.skipSilence ?: false,
        gainDb = row?.gainDb ?: 0.0f,
      ),
    )
  }

  /**
   * The reverse of [markFinished]: the listener says "I have not finished this".
   *
   * Clears the flag on every file and leaves `lastPlayedAtEpochMs` alone -- "unfinished" is not
   * "just played". Two rows need more than that:
   *
   * - **one with no position** says only that [markFinished] ran on a last file never opened. It is
   *   deleted, so the file the listener really was in is the newest again;
   * - **one at the very end of its file** goes back to the start of it. That is a book heard to its
   *   end, and pressing Resume a second before the end would finish it again.
   */
  suspend fun markUnfinished(bookId: String) {
    val files = filesOf(bookId)
    val existing = progressFor(files.map { it.id })
    for (file in files) {
      val row = existing[file.id]?.takeIf { it.isFinished } ?: continue
      if (row.positionMs == 0L) {
        mediaProgressDao.clear(listOf(file.id))
        continue
      }
      val atTheEnd = row.positionMs >= file.durationSeconds * 1_000L - END_TOLERANCE_MS
      mediaProgressDao.upsert(
        row.copy(isFinished = false, positionMs = if (atTheEnd) 0L else row.positionMs),
      )
    }
  }

  /**
   * Every audiobook file, mapped to its book. The input to `AudiobookSnapshot` (Task 6), which is
   * what makes "only books resume" structural rather than conventional: a media id absent from
   * this map is not an audiobook, and the resume policy has nothing to answer with.
   */
  fun observeAudiobookItems(): Flow<Map<String, String>> =
    audiobookDao.observeItems(LibraryRole.AUDIOBOOKS)
      .map { rows -> rows.associate { it.mediaId to (it.albumId ?: it.mediaId) } }

  /**
   * Every book's file ids **in play order**, keyed by book id. The input `AudiobookSnapshot` needs
   * to apply [BookFinish] -- "is the *last* file the newest thing heard" -- without a Room read per
   * book, and ordered by the same comparator the shelf uses.
   */
  fun observeBookFileOrder(): Flow<Map<String, List<String>>> =
    audiobookDao.observeItems(LibraryRole.AUDIOBOOKS).map { rows ->
      rows.groupBy { it.albumId ?: it.mediaId }.mapValues { (_, files) ->
        BookSummaries.playOrderOf(files, { it.discNumber }, { it.trackNumber }, { it.sortTitle }, { it.mediaId })
          .map { it.mediaId }
      }
    }

  private suspend fun filesOf(bookId: String): List<SongEntity> =
    audiobookDao.files(bookId, LibraryRole.AUDIOBOOKS)

  private suspend fun progressFor(mediaIds: List<String>): Map<String, MediaProgressEntity> =
    mediaIds.chunked(MAX_IDS_PER_QUERY)
      .flatMap { mediaProgressDao.findIn(it) }
      .associateBy { it.mediaId }

  /**
   * Clamped on the way **out** as well as on the way in, so a row that got past the setters -- a
   * hand-edited database, a future bug, a `NaN` from arithmetic on a corrupt `REAL` column --
   * still cannot reach `ExoPlayer.setPlaybackSpeed`, which throws from inside a listener callback
   * and surfaces as playback dying with no message.
   */
  private fun BookSettingsEntity?.toSettings(bookId: String): BookSettings = when (this) {
    null -> BookSettings.default(bookId)
    else -> BookSettings(bookId, BookSettings.clampSpeed(speed), skipSilence)
  }

  companion object {
    /** A position this close to a file's end counts as "at the end" for [markUnfinished]. */
    private const val END_TOLERANCE_MS = 1_000L

    /** SQLite before Android 11 refuses a statement with more than 999 variables. */
    private const val MAX_IDS_PER_QUERY = 900

    /**
     * A book is an album; a file with no album is its own book.
     *
     * Both overloads exist because callers hold whichever of the two types is nearer to hand, and
     * the alternative -- everyone writing `song.albumId ?: song.id` -- is exactly how one screen
     * ends up disagreeing with another about what a book is.
     */
    fun bookIdOf(song: Song): String = song.albumId ?: song.id

    fun bookIdOf(song: SongEntity): String = song.albumId ?: song.id
  }
}
