package io.github.helios57.nitrosonic

import java.io.IOException
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.Response

/**
 * Refuses an answer that is an error message rather than a picture.
 *
 * Subsonic reports a failed `getCoverArt` with status 200 and a JSON or XML body. An image loader
 * that goes by the status keeps that body on disk as the cover, under the cover's own key, and the
 * picture then stays missing after the server has it again.
 *
 * Only what is certainly text is refused. A server that says `application/octet-stream`, or
 * nothing, may still have sent a picture, and the decoder finds out.
 */
internal object ImagesOnly : Interceptor {

  override fun intercept(chain: Interceptor.Chain): Response {
    val response = chain.proceed(chain.request())
    val type = response.body.contentType()
    if (response.isSuccessful && type != null && type.isText()) {
      response.close()
      // Without the URL: it carries the token that opens the whole account.
      throw IOException("The server answered a cover request with $type")
    }
    return response
  }

  private fun MediaType.isText(): Boolean =
    type != "image" && (type == "text" || subtype.endsWith("json") || subtype.endsWith("xml"))
}
