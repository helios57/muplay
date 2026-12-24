package io.github.helios57.nitrosonic.media

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import okio.Buffer

/** One second of a 440 Hz tone, the silence, and one more second of the tone. 16 bit mono. */
internal fun toneSilenceTone(silenceSeconds: Int): ByteArray {
  val rate = 16_000
  val dataBytes = (silenceSeconds + 2) * rate * 2
  val wav = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
  wav.put("RIFF".toByteArray()).putInt(36 + dataBytes).put("WAVEfmt ".toByteArray())
    .putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
    .put("data".toByteArray()).putInt(dataBytes)
  repeat((silenceSeconds + 2) * rate) { frame ->
    val isTone = frame / rate == 0 || frame / rate == silenceSeconds + 1
    val sample = if (isTone) sin(2 * PI * 440 * frame / rate) * Short.MAX_VALUE / 2 else 0.0
    wav.putShort(sample.toInt().toShort())
  }
  return wav.array()
}

/** Answers every request with [wav]. */
internal fun wavDispatcher(wav: ByteArray): Dispatcher = object : Dispatcher() {
  override fun dispatch(request: RecordedRequest) = MockResponse.Builder()
    .addHeader("Content-Type", "audio/wav")
    .body(Buffer().write(wav))
    .build()
}
