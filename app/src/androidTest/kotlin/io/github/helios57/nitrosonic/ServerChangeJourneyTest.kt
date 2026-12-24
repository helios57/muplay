package io.github.helios57.nitrosonic

import android.Manifest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.rule.GrantPermissionRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Tier 2: **changing the server the app is connected to**, which was not possible at all.
 *
 * `SetupRoute` was `NitrosonicApp`'s start destination and nothing else. There was no `entry` reachable
 * from any screen, `CredentialStore.clear()` had no caller anywhere in the app, and
 * `StartDestinationViewModel` sent every launch with stored credentials straight to the library. So
 * a user who mistyped a server URL, changed their Navidrome password, moved servers, or wanted
 * their password off a phone they were selling had exactly one route: uninstall.
 *
 * This journey walks the route that now exists, on the real app against the real container, and it
 * is deliberately the *whole* route rather than a composition of the section on its own -- the
 * defect was never in a widget, it was that no path led to one.
 *
 * **It signs out for real**, which destroys the AndroidKeystore key and leaves the app on setup.
 * That is safe for the suite because every journey reaches the library through
 * [reachLibraryScreen], which handles both starting states; it is the same reason
 * `FirstRunJourneyTest` can run in any position. Library *tags* survive a sign-out by design, so
 * the app comes back to a tagged mirror and the next journey's setup pass is the short one.
 *
 * camelCase names, per CLAUDE.md: D8 refuses spaces in any SimpleName at `minSdk 26`.
 */
@RunWith(AndroidJUnit4::class)
class ServerChangeJourneyTest {

  /**
   * Ordered before the activity launches, because from API 33 [MainActivity] asks for
   * `POST_NOTIFICATIONS` on start and an ungranted permission puts a **system dialog** over the
   * whole UI. Measured on a device with the permission revoked: this class failed with
   * `IllegalStateException: No compose hierarchies found in the app`, from the first
   * `waitUntil` in `reachLibraryScreen` -- a message that names Compose and the activity and says
   * nothing about a permission.
   */
  @get:Rule(order = 0)
  val notificationPermission: GrantPermissionRule =
    GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)

  @get:Rule(order = 1)
  val composeRule = createAndroidComposeRule<MainActivity>()

  @Test
  fun theSettingsScreenNamesTheServerTheAppIsConnectedTo() {
    composeRule.reachLibraryScreen()
    composeRule.onNodeWithContentDescription(SETTINGS_LABEL).performClick()

    composeRule.waitUntil(TIMEOUT_MILLIS) {
      composeRule.onAllNodesWithText(SERVER_TITLE).fetchSemanticsNodes().isNotEmpty()
    }
    // The real URL and the real username, read back out of the real credential store. Asserting
    // the *values* rather than the presence of a heading is the point: a section wired to the
    // wrong flow, or one that lost the identity mapping, renders a heading either way.
    composeRule.onNodeWithText(SERVER_URL).assertIsDisplayed()
    composeRule.onNodeWithText("Signed in as $USERNAME").assertIsDisplayed()
  }

  /** Setup asks what each library is for once, and a wrong tap there used to be for good. */
  @Test
  fun aLibraryTaggedWronglyInSetupIsCorrectedInSettings() {
    composeRule.reachLibraryScreen()
    openLibrariesInSettings()
    choice(AUDIOBOOKS_IS_AUDIOBOOKS).assertIsSelected()
    try {
      choice(AUDIOBOOKS_IS_MUSIC).performClick()
      composeRule.waitUntil(TIMEOUT_MILLIS) { runCatching { choice(AUDIOBOOKS_IS_MUSIC).assertIsSelected() }.isSuccess }

      // Stored, and not only drawn.
      composeRule.pressBackToLibraryScreen()
      openLibrariesInSettings()
      choice(AUDIOBOOKS_IS_MUSIC).assertIsSelected()
      choice(AUDIOBOOKS_IS_AUDIOBOOKS).assertIsNotSelected()
    } finally {
      // Every other journey needs its audiobooks.
      choice(AUDIOBOOKS_IS_AUDIOBOOKS).performClick()
      composeRule.waitUntil(TIMEOUT_MILLIS) { runCatching { choice(AUDIOBOOKS_IS_AUDIOBOOKS).assertIsSelected() }.isSuccess }
    }
  }

  private fun openLibrariesInSettings() {
    composeRule.onNodeWithContentDescription(SETTINGS_LABEL).performClick()
    composeRule.waitUntil(TIMEOUT_MILLIS) {
      composeRule.onAllNodesWithContentDescription(AUDIOBOOKS_IS_AUDIOBOOKS).fetchSemanticsNodes().isNotEmpty()
    }
  }

  private fun choice(description: String) =
    composeRule.onNodeWithContentDescription(description).performScrollTo()

  /**
   * A mis-tap must not destroy a credential. This is the only control in the app that asks twice,
   * and it sits directly above switches where a mis-tap costs nothing -- so "does Cancel actually
   * cancel" is a real question rather than a formality.
   */
  @Test
  fun signingOutAsksFirstAndCancellingLeavesTheServerConnected() {
    composeRule.reachLibraryScreen()
    composeRule.onNodeWithContentDescription(SETTINGS_LABEL).performClick()
    composeRule.waitUntil(TIMEOUT_MILLIS) {
      composeRule.onAllNodesWithText(SERVER_TITLE).fetchSemanticsNodes().isNotEmpty()
    }

    composeRule.onNodeWithText(SIGN_OUT_LABEL).performClick()
    composeRule.onNodeWithText(SIGN_OUT_CONFIRM_TITLE).assertIsDisplayed()
    composeRule.onNodeWithText(CANCEL_LABEL).performClick()

    // Still on settings, still connected -- and the URL is read back out of the store rather than
    // remembered by the composable, so this fails if Cancel cleared anything.
    composeRule.onNodeWithText(SERVER_URL).assertIsDisplayed()
  }

  /**
   * Every control on the **assembled** settings screen is big enough to hit, and no two of them
   * share the pixels they claim.
   *
   * This screen is the one place in the app whose contents no single module owns: `:feature:settings`
   * draws a title and a divider, and each row on it arrives from a different feature's
   * `SettingsSection`. A sweep inside any of those modules composes its own section alone, at
   * whatever spacing that composition happens to give it. Only here are the destructive sign-out
   * button, the renderer-direct switch and the integrations rows laid out together, by the real
   * screen, at the real spacing -- which is the only arrangement a user ever sees.
   */
  @Test
  fun everyControlOnTheAssembledSettingsScreenIsBigEnoughToTap() {
    composeRule.reachLibraryScreen()
    composeRule.onNodeWithContentDescription(SETTINGS_LABEL).performClick()
    composeRule.waitUntil(TIMEOUT_MILLIS) {
      composeRule.onAllNodesWithText(SERVER_TITLE).fetchSemanticsNodes().isNotEmpty()
    }

    composeRule.assertEveryTapTargetIsBigEnough()
  }

  /**
   * And the confirmation dialog, which is a different layout with its own two buttons side by side.
   *
   * Worth its own case rather than a second sweep in the one above: a dialog composes into a
   * separate window, so the controls behind the scrim are still in the tree and the two that
   * matter are the ones on top.
   */
  @Test
  fun theSignOutConfirmationsButtonsAreBigEnoughToTap() {
    composeRule.reachLibraryScreen()
    composeRule.onNodeWithContentDescription(SETTINGS_LABEL).performClick()
    composeRule.waitUntil(TIMEOUT_MILLIS) {
      composeRule.onAllNodesWithText(SERVER_TITLE).fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithText(SIGN_OUT_LABEL).performClick()
    composeRule.onNodeWithText(SIGN_OUT_CONFIRM_TITLE).assertIsDisplayed()

    composeRule.assertEveryTapTargetIsBigEnough()

    // Left as it was found: this class's other journeys assume no dialog is up.
    composeRule.onNodeWithText(CANCEL_LABEL).performClick()
  }

  /**
   * **The defect, end to end.** Confirming lands the app back on setup with the credentials gone.
   *
   * The assertion is on the setup screen's own field labels rather than on the settings screen
   * being absent, because "the screen I came from is no longer showing" is satisfied by a crash.
   */
  @Test
  fun signingOutClearsTheCredentialsAndReturnsToSetup() {
    composeRule.reachLibraryScreen()
    composeRule.onNodeWithContentDescription(SETTINGS_LABEL).performClick()
    composeRule.waitUntil(TIMEOUT_MILLIS) {
      composeRule.onAllNodesWithText(SERVER_TITLE).fetchSemanticsNodes().isNotEmpty()
    }

    composeRule.onNodeWithText(SIGN_OUT_LABEL).performClick()
    composeRule.onNodeWithText(SIGN_OUT_CONFIRM_TITLE).assertIsDisplayed()
    // **Inside the dialog, by ancestry, and not by index.**
    //
    // The dialog's confirm button carries the same label as the row that opened it, so with the
    // dialog up there are two nodes reading "Sign out". The first version of this line took
    // `onAllNodesWithText(...)[0]` on the reasoning that the dialog is on top -- it is not: index 0
    // is the row behind the scrim, and clicking it merely sets `confirming = true` again. The
    // symptom was a 20-second `ComposeTimeoutException` on the wait below, which reads exactly like
    // "sign-out is broken" and is not.
    composeRule.onNode(hasText(SIGN_OUT_LABEL) and hasAnyAncestor(isDialog())).performClick()

    composeRule.waitUntil(TIMEOUT_MILLIS) {
      composeRule.onAllNodesWithText(SERVER_URL_LABEL).fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithText(SERVER_URL_LABEL).assertIsDisplayed()
    composeRule.onNodeWithText(PASSWORD_LABEL).assertIsDisplayed()

    // **The back stack was reset, not pushed onto**, and the assertion is that back leaves the
    // app rather than that some screen is on show.
    //
    // `:app` turns `SetupRoute` into a clear-and-add, so after a sign-out the stack holds exactly
    // one entry and a back press pops it and finishes the activity -- the same thing back does on
    // a first run, which is what this state *is*. Without the reset the stack would be
    // [Library, Settings, Setup] and back would reveal the settings screen, sitting over a library
    // built from credentials that no longer exist; `DESTROYED` is therefore a strictly stronger
    // claim than "setup is still showing", and one that only the reset can satisfy.
    //
    // Back leaves the app, and that is the assertion.
    //
    // After the reset the stack holds exactly one entry, so Navigation 3 disables its own back
    // handler and the gesture reaches the system, which finishes the activity -- the same thing
    // back does on a first run, which is the state this *is*. Without the reset the stack would be
    // [Library, Settings, Setup], the handler would be enabled, and back would reveal the settings
    // screen over a library built from credentials that no longer exist. So `DESTROYED` is a
    // strictly stronger claim than "setup is still showing", and only the reset can satisfy it.
    //
    // Two wrong versions of this assertion were measured before this one, and both misread the
    // same evidence: asserting the setup screen still showed failed with
    // `IllegalStateException: No compose hierarchies found` (no semantics owners, because the
    // activity is going away), and reading `scenario.state` immediately after the press read
    // `STARTED`, because `finish()` is asynchronous. Hence the poll rather than a bare read.
    composeRule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
    val deadline = System.currentTimeMillis() + TIMEOUT_MILLIS
    while (composeRule.activityRule.scenario.state != Lifecycle.State.DESTROYED &&
      System.currentTimeMillis() < deadline
    ) {
      Thread.sleep(POLL_MILLIS)
    }
    assertThat(composeRule.activityRule.scenario.state).isEqualTo(Lifecycle.State.DESTROYED)
  }

  /**
   * The other half of a sign-out: signing in again **without leaving the app**.
   *
   * The library's view model lives as long as the activity does, so the one that comes back is the
   * one that read the library before the sign-out took it away. Nothing opens it a second time, so
   * it has to notice the new sign-in by itself; if it does not, the library stays empty until the
   * app is restarted. [reachLibraryScreen] waits for a finished sync and for the seeded album.
   */
  @Test
  fun signingInAgainAfterASignOutBringsTheLibraryBack() {
    composeRule.reachLibraryScreen()
    composeRule.onNodeWithContentDescription(SETTINGS_LABEL).performClick()
    composeRule.waitUntil(TIMEOUT_MILLIS) {
      composeRule.onAllNodesWithText(SIGN_OUT_LABEL).fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithText(SIGN_OUT_LABEL).performClick()
    composeRule.onNode(hasText(SIGN_OUT_LABEL) and hasAnyAncestor(isDialog())).performClick()
    composeRule.waitUntil(TIMEOUT_MILLIS) {
      composeRule.onAllNodesWithText(SERVER_URL_LABEL).fetchSemanticsNodes().isNotEmpty()
    }
    // The premise: signed out, there is nothing left to show and nothing that says it is current.
    assertThat(runBlocking { journeyWatermarkDao().read() }).isNull()

    composeRule.reachLibraryScreen()
  }

  private companion object {
    /**
     * This journey's own copies, per `JourneyNavigation.kt`'s rule: a string this test makes a
     * claim about is the black-box contract with what a user sees, and sharing a constant with the
     * production source would let a wording change pass unnoticed.
     */
    /**
     * The top bar's settings control -- an **icon**, matched by its `contentDescription`.
     *
     * It used to be a `TextButton` in the library screen's own button row and was matched by text.
     * Settings is not a library action, so the restructure moved it to the app bar, and a
     * `onNodeWithText` would silently stop finding it: a journey that cannot find its first control
     * fails on that click rather than on the thing it is testing.
     */
    const val SETTINGS_LABEL = "Settings"
    const val SERVER_TITLE = "Server"
    const val SIGN_OUT_LABEL = "Sign out"
    const val SIGN_OUT_CONFIRM_TITLE = "Sign out of this server?"
    const val CANCEL_LABEL = "Cancel"
    const val SERVER_URL_LABEL = "Server URL"
    const val PASSWORD_LABEL = "Password"

    /** The two answers for the container's audiobook library. */
    const val AUDIOBOOKS_IS_MUSIC = "Audiobooks: Music"
    const val AUDIOBOOKS_IS_AUDIOBOOKS = "Audiobooks: Audiobooks"

    const val TIMEOUT_MILLIS = 20_000L

    /** Lifecycle polling: `finish()` is asynchronous and no compose hierarchy survives to wait on. */
    const val POLL_MILLIS = 50L
  }
}
