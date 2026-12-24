package io.github.helios57.nitrosonic.media

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ProgressGateTest {

  private val gate = ProgressGate()
  private val written = mutableListOf<String>()

  private suspend fun write(mediaId: String) = gate.writing(mediaId) { written += mediaId }

  @Test
  fun `a file the listener decided about is not written until it is heard again`() = runBlocking<Unit> {
    gate.holding(listOf("one", "two")) { written += "the listener" }

    write("one")
    write("two")
    write("song")
    assertThat(written).containsExactly("the listener", "song")

    gate.release("one")
    write("one")
    write("two")
    assertThat(written).containsExactly("the listener", "song", "one")
  }

  @Test
  fun `a write already waiting when the listener decides is dropped`() = runBlocking<Unit> {
    val changing = CompletableDeferred<Unit>()
    launch(Dispatchers.Unconfined) { gate.holding(listOf("one")) { changing.await() } }
    // The ticker looked at the player just before the tap, and arrives while the rows change.
    launch(Dispatchers.Unconfined) { write("one") }
    changing.complete(Unit)
    yield()

    assertThat(written).isEmpty()
  }
}
