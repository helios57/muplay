package io.github.helios57.nitrosonic.database

import io.github.helios57.nitrosonic.model.SubsonicCredentials
import io.github.helios57.nitrosonic.network.SubsonicSource
import io.github.helios57.nitrosonic.network.SubsonicSourceFactory
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Builds a [SubsonicSource] from whatever credentials are stored right now.
 *
 * Every repository that talks to the server injects this rather than a `SubsonicSource` directly,
 * because there is no source to inject until the user has signed in, and the answer changes when
 * they sign into a different server. The credentials are read per call, which is what makes "sign
 * out, sign into another server" work with no invalidation logic; the source built from them is
 * kept for as long as they are the same.
 */
@Singleton
class SubsonicSourceProvider @Inject constructor(
  private val credentialStore: CredentialStore,
  private val factory: SubsonicSourceFactory,
) {
  private class Built(val credentials: SubsonicCredentials, val source: SubsonicSource)

  @Volatile
  private var last: Built? = null

  suspend fun current(): SubsonicSource {
    val credentials = credentialStore.load() ?: throw NotConfiguredException()
    last?.let { if (it.credentials == credentials) return it.source }
    return factory.create(credentials).also { last = Built(credentials, it) }
  }
}
