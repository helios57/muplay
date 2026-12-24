package io.github.helios57.nitrosonic

import java.io.IOException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class ImagesOnlyTest {

  /** A real client whose last interceptor is the server. */
  private fun fetch(contentType: String?, code: Int = 200): Response =
    OkHttpClient.Builder()
      .addInterceptor(ImagesOnly)
      .addInterceptor { chain ->
        Response.Builder()
          .request(chain.request())
          .protocol(Protocol.HTTP_1_1)
          .code(code)
          .message("")
          .body("x".toResponseBody(contentType?.toMediaType()))
          .build()
      }
      .build()
      .newCall(Request.Builder().url("https://music.example.com/rest/getCoverArt?t=secret").build())
      .execute()

  @Test
  fun `an error message with status 200 is not a cover`() {
    for (type in listOf("application/json", "application/xml", "text/xml; charset=utf-8", "text/html")) {
      assertThatThrownBy { fetch(type) }.describedAs(type)
        .isInstanceOf(IOException::class.java)
        .hasMessageNotContaining("secret")
    }
  }

  @Test
  fun `pictures pass, and so does an answer that does not say what it is`() {
    for (type in listOf("image/jpeg", "image/svg+xml", "application/octet-stream", null)) {
      fetch(type).use { assertThat(it.code).describedAs("$type").isEqualTo(200) }
    }
  }

  @Test
  fun `a refusal with its own status is left to the image loader`() {
    fetch("application/json", code = 404).use { assertThat(it.code).isEqualTo(404) }
  }
}
