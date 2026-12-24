package io.github.helios57.nitrosonic.database

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import io.github.helios57.nitrosonic.network.SubsonicSourceFactory
import java.io.File
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** On a device because the credentials it reads are sealed with a real Keystore key. */
@RunWith(AndroidJUnit4::class)
class SubsonicSourceProviderTest {

  private lateinit var file: File
  private lateinit var store: CredentialStore
  private lateinit var provider: SubsonicSourceProvider
  private val builtFor = mutableListOf<SubsonicCredentials>()

  private val alice = SubsonicCredentials("http://localhost:4533", "alice", "sesame")

  @Before
  fun setUp() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    file = File(context.filesDir, "source-provider-test-${System.nanoTime()}.preferences_pb")
    store = CredentialStore(PreferenceDataStoreFactory.create { file })
    provider = SubsonicSourceProvider(
      store,
      SubsonicSourceFactory {
        builtFor += it
        FakeSubsonicSource()
      },
    )
  }

  @After
  fun tearDown(): Unit = runTest {
    store.clear()
    file.delete()
  }

  @Test
  fun theSameAccountKeepsItsSource(): Unit = runTest {
    store.save(alice)

    val first = provider.current()

    assertThat(provider.current()).isSameAs(first)
    assertThat(builtFor).containsExactly(alice)
  }

  @Test
  fun anotherAccountAnotherPasswordAndASignOutAreEachNoticedAtOnce(): Unit = runTest {
    store.save(alice)
    val first = provider.current()

    store.save(alice.copy(password = "changed"))
    val second = provider.current()
    assertThat(second).isNotSameAs(first)

    store.save(SubsonicCredentials("http://other:4533", "bob", "changed"))
    assertThat(provider.current()).isNotSameAs(second)
    assertThat(builtFor.map { it.username }).containsExactly("alice", "alice", "bob")

    store.clear()
    val afterSignOut = runCatching { provider.current() }
    assertThat(afterSignOut.exceptionOrNull()).isInstanceOf(NotConfiguredException::class.java)
  }
}
