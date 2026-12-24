package io.github.helios57.nitrosonic.media

import java.io.File
import java.nio.file.Path
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class CoverFilesTest {

  @TempDir lateinit var parent: Path

  private val directory: File get() = parent.resolve("covers").toFile()
  private val covers: CoverFiles get() = CoverFiles(directory)

  @Test
  fun `a cover is there again after a restart, and only under its own id`() {
    covers.write("al-1", byteArrayOf(1, 2, 3))

    assertThat(covers.read("al-1")).containsExactly(1, 2, 3)
    assertThat(covers.read("al-2")).isNull()
  }

  @Test
  fun `an id that looks like a path stays inside the directory`() {
    // The id is whatever the server says it is.
    covers.write("../outside", byteArrayOf(1))

    assertThat(parent.toFile().list()).containsExactly("covers")
    assertThat(covers.read("../outside")).containsExactly(1)
  }

  @Test
  fun `the cover shown longest ago makes room for a new one`() {
    repeat(CoverFiles.KEPT) { covers.write("al-$it", byteArrayOf(1)) }
    directory.listFiles()!!.forEach { it.setLastModified(1_000_000L) }
    covers.write("al-1", byteArrayOf(1))
    covers.read("al-0")
    val old = directory.listFiles()!!.count { it.lastModified() == 1_000_000L }

    covers.write("new", byteArrayOf(9))

    assertThat(directory.list()).hasSize(CoverFiles.KEPT)
    assertThat(covers.read("new")).containsExactly(9)
    assertThat(covers.read("al-0")).describedAs("it had just been shown").isNotNull()
    assertThat(directory.listFiles()!!.count { it.lastModified() == 1_000_000L }).isEqualTo(old - 1)
  }

  @Test
  fun `nothing is left after a sign-out`() {
    covers.write("al-1", byteArrayOf(1))

    covers.clear()

    assertThat(covers.read("al-1")).isNull()
    assertThat(directory).doesNotExist()
  }

  @Test
  fun `a cover that cannot be kept is no reason to fail`() {
    directory.writeText("a file where the directory should be")

    covers.write("al-1", byteArrayOf(1))

    assertThat(covers.read("al-1")).isNull()
  }
}
