package io.github.helios57.nitrosonic.media

import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer

/**
 * Lets half of every answer that [stalls] through at once, and then nothing until [resumed] opens.
 * A reader that is interrupted meanwhile takes a moment to notice, as on a real connection.
 */
internal class HalfWayStall(private val stalls: (Request) -> Boolean = { true }) : Interceptor {

  val reached = CountDownLatch(1)
  val resumed = CountDownLatch(1)

  override fun intercept(chain: Interceptor.Chain): Response {
    val response = chain.proceed(chain.request())
    if (!stalls(chain.request())) return response
    val length = response.body.contentLength()
    val body = HalfThenStall(response.body.bytes()).buffer().asResponseBody(response.body.contentType(), length)
    return response.newBuilder().body(body).build()
  }

  private inner class HalfThenStall(audio: ByteArray) : Source {
    private val left = Buffer().write(audio)
    private val half = audio.size / 2L

    override fun read(sink: Buffer, byteCount: Long): Long {
      if (left.size <= half) awaitResumed()
      return left.read(sink, if (left.size > half) minOf(byteCount, left.size - half) else byteCount)
    }

    private fun awaitResumed() = try {
      reached.countDown()
      resumed.await()
    } catch (_: InterruptedException) {
      Thread.sleep(300)
      throw InterruptedIOException("hung up on")
    }

    override fun timeout() = Timeout.NONE

    override fun close() = Unit
  }
}
