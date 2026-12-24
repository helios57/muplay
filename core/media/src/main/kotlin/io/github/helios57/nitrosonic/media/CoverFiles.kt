package io.github.helios57.nitrosonic.media

import java.io.File
import java.security.MessageDigest

/**
 * The covers the lock screen, the notification and the car have shown, so that they show them again
 * without the network.
 *
 * The app's own screens have Coil's cache. The session has none: Media3 keeps the one picture it
 * showed last, so every track change fetched its cover from the server, with the screen off, and a
 * playlist kept on the phone for a journey had no covers on the lock screen during it.
 *
 * By the cover's id and never by the URL, which carries the account's credentials. The file name is
 * a digest of the id because the id is whatever the server says it is. Taken away on sign-out: an
 * id means something else on another server.
 */
class CoverFiles(private val directory: File) {

  fun read(coverArtId: String): ByteArray? {
    val file = fileOf(coverArtId)
    return runCatching { file.readBytes() }.getOrNull()?.also {
      // The one shown longest ago is the first to go.
      file.setLastModified(System.currentTimeMillis())
    }
  }

  /** Never throws: with the disk full there is a cover this time and none kept. */
  fun write(coverArtId: String, bytes: ByteArray) {
    runCatching {
      directory.mkdirs()
      val temporary = File.createTempFile("cover", null, directory)
      temporary.writeBytes(bytes)
      if (!temporary.renameTo(fileOf(coverArtId))) temporary.delete()
      directory.listFiles().orEmpty()
        .sortedByDescending { it.lastModified() }
        .drop(KEPT)
        .forEach { it.delete() }
    }
  }

  fun clear() {
    directory.deleteRecursively()
  }

  private fun fileOf(coverArtId: String): File {
    val digest = MessageDigest.getInstance("SHA-256").digest(coverArtId.toByteArray())
    return File(directory, digest.joinToString("") { "%02x".format(it) })
  }

  companion object {
    const val DIRECTORY = "session_covers"

    /** At some fifty kilobytes a cover, about ten megabytes. */
    const val KEPT = 200
  }
}
