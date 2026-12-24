package io.github.helios57.nitrosonic

import android.Manifest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import dagger.hilt.android.EntryPointAccessors
import io.github.helios57.nitrosonic.database.CredentialStoreEntryPoint
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import io.github.helios57.nitrosonic.setup.LibraryRepositoryEntryPoint
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Somebody signed in long ago, and since then their server got one more library.
 *
 * The app has to ask what it is for, and nothing else: the address and the password are known.
 */
@RunWith(AndroidJUnit4::class)
class NewLibraryJourneyTest {

  private val composeRule = createAndroidComposeRule<MainActivity>()

  @get:Rule(order = 0)
  val notificationPermission: GrantPermissionRule =
    GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)

  /** Before the activity, which decides where it opens as it starts: see `FirstRunJourneyTest`. */
  @get:Rule(order = 1)
  val rules: RuleChain = RuleChain.outerRule(OneLibraryNeverAskedAbout()).around(composeRule)

  private inner class OneLibraryNeverAskedAbout : ExternalResource() {
    override fun before() = runBlocking {
      credentialStore().save(SubsonicCredentials(SERVER_URL, USERNAME, PASSWORD))
      libraryRepository().refreshFromServer()
      libraryRepository().setRole(MUSIC, LibraryRole.MUSIC)
      libraryRepository().setRole(AUDIOBOOKS, LibraryRole.UNASSIGNED)
    }
  }

  @Test
  fun aNewLibraryIsAskedAboutWithoutSigningInAgain() {
    composeRule.waitUntil(TIMEOUT_MILLIS) {
      composeRule.onAllNodesWithText("Your server has a new library").fetchSemanticsNodes().isNotEmpty()
    }
    assertThat(composeRule.onAllNodesWithText("Server URL").fetchSemanticsNodes()).isEmpty()
    composeRule.onNodeWithText("Continue").assertIsNotEnabled()

    composeRule.onNodeWithContentDescription("Audiobooks: Audiobooks").performClick()
    composeRule.waitUntil(TIMEOUT_MILLIS) {
      runBlocking { libraryRepository().idsWithRole(LibraryRole.AUDIOBOOKS) } == listOf(AUDIOBOOKS)
    }
    composeRule.onNodeWithText("Continue").performClick()

    composeRule.waitUntil(TIMEOUT_MILLIS) {
      composeRule.onAllNodesWithText("Shuffle this library").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithText("Shuffle this library").assertIsDisplayed()
  }

  private fun libraryRepository() =
    EntryPointAccessors.fromApplication(context(), LibraryRepositoryEntryPoint::class.java)
      .libraryRepository()

  private fun credentialStore() =
    EntryPointAccessors.fromApplication(context(), CredentialStoreEntryPoint::class.java)
      .credentialStore()

  private fun context() =
    InstrumentationRegistry.getInstrumentation().targetContext.applicationContext

  private companion object {
    /** The container's libraries, in the order the screen lists them. */
    const val MUSIC = 1
    const val AUDIOBOOKS = 2
    const val TIMEOUT_MILLIS = 30_000L
  }
}
