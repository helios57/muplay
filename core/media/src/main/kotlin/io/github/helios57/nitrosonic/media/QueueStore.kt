package io.github.helios57.nitrosonic.media

import io.github.helios57.nitrosonic.database.AccountScopedData
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * **The play queue, on disk.**
 *
 * The queue used to exist only inside the player. Media3 stops a service that has sat paused for
 * a few minutes, and the system reclaims the process soon after, so a listener who paused, put the
 * phone down and came back found "Nothing playing" and the queue gone. [QueueKeeper] writes the
 * queue here as it changes; the service reads it back when it starts with an empty player, and
 * `NitrosonicLibraryCallback.onPlaybackResumption` offers it to a headset's play button.
 *
 * One file for the songs and a small one for the place in them, each replaced whole through a
 * temporary sibling and a rename, so a process killed mid-write leaves the previous queue rather
 * than half of a new one. Cleared on sign-out: a queue is the account's songs, and the next
 * account's server would not know their ids.
 *
 * Nothing here throws when the disk is full: what is lost is the queue after a restart, and an
 * exception in the service's scope would have taken the music with it.
 */
class QueueStore(private val file: File) : AccountScopedData {

  private val placeFile = File(file.path + PLACE_SUFFIX)

  /** One at a time and in the order asked for: a place written after its queue is a place in it. */
  private val writer = Dispatchers.IO.limitedParallelism(1)

  /** The id of the queue [file] holds, once this process has written one. Guarded by [file]. */
  private var written: String? = null

  suspend fun load(): SavedQueue? = withContext(writer) {
    synchronized(file) { read(file)?.let { SavedQueueCodec.decode(it, read(placeFile)) } }
  }

  /** Whether the queue is now in the file. */
  suspend fun save(queue: SavedQueue): Boolean = withContext(writer) { write(queue) }

  /**
   * Only where the player is in the queue [save] wrote last, which is all that changes while it
   * plays. The songs of a long playlist are hundreds of kilobytes, and were written with it every
   * fifteen seconds. Nothing at all when there is no such queue, as after a sign-out.
   */
  suspend fun savePlace(currentIndex: Int, positionMs: Long): Unit = withContext(writer) {
    synchronized(file) {
      written?.let { replace(placeFile, SavedQueueCodec.encode(SavedPlace(it, currentIndex, positionMs))) }
    }
  }

  /** For `onDestroy`, which must finish the write before the process may be torn down. */
  fun saveBlocking(queue: SavedQueue) {
    write(queue)
  }

  override suspend fun clear() {
    withContext(writer) { clearBlocking() }
  }

  /** [clear] for `onDestroy`, as [saveBlocking] is [save]. */
  fun clearBlocking() {
    synchronized(file) {
      written = null
      placeFile.delete()
      file.delete()
    }
  }

  private fun write(queue: SavedQueue): Boolean = synchronized(file) {
    val id = UUID.randomUUID().toString()
    replace(file, SavedQueueCodec.encode(queue, id)).also { if (it) written = id }
  }

  private fun read(from: File): String? = runCatching { from.takeIf { it.isFile }?.readText() }.getOrNull()

  private fun replace(target: File, text: String): Boolean {
    target.parentFile?.mkdirs()
    val temporary = File(target.path + ".tmp")
    return runCatching { temporary.writeText(text) }.isSuccess && temporary.renameTo(target)
  }

  companion object {
    const val FILE_NAME = "play_queue.json"

    private const val PLACE_SUFFIX = ".place"
  }
}
