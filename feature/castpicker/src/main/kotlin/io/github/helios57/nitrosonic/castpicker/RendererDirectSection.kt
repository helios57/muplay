package io.github.helios57.nitrosonic.castpicker

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import io.github.helios57.nitrosonic.database.CastSettings
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.settings.MoreAbout
import io.github.helios57.nitrosonic.settings.SettingsSection
import io.github.helios57.nitrosonic.settings.SwitchRow
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** The switch's own label. */
const val RENDERER_DIRECT_TITLE: String = "Let speakers play straight from your server"

/** The one sentence under it, and it is the recommendation. */
const val RENDERER_DIRECT_SUMMARY: String = "Leave this off unless a speaker cannot reach this phone."

/**
 * What it costs, always on the screen: a warning behind a button is a warning nobody has read.
 * [RENDERER_DIRECT_EXPLANATION] says why.
 */
const val RENDERER_DIRECT_WARNING: String =
  "When this is on, the speaker is given your login, and others in your home network can see it."

/**
 * The three consequences, for whoever wants to know. Each is asserted by keyword in
 * `RendererDirectCopyTest`, because "someone shortened it" breaks nothing else.
 *
 * 1. **The token.** A Subsonic stream URL carries `u`, `t` and `s` -- `md5(password + salt)` and
 *    the salt -- which is as good as the password and does not expire. Speakers are sent it over
 *    plain HTTP and write it into their own logs.
 * 2. **TLS.** The speaker, not this phone, has to trust the server's certificate.
 * 3. **The connection.** The bytes travel over the speaker's link, and nothing this phone is set
 *    to applies to it.
 *
 * No example URL, here or anywhere: this repository does not write a credential-bearing stream URL
 * down, and the same test asserts that.
 */
const val RENDERER_DIRECT_EXPLANATION: String =
  "Normally the music goes through this phone, and the speaker never sees your server. With this " +
    "on, the speaker gets an address on your server and fetches the music itself.\n\n" +
    "That address carries an access token made from your password. It does not expire, it is as " +
    "good as the password, and speakers write the addresses they are given into their own logs.\n\n" +
    "The speaker has to trust your server's TLS certificate by itself. If it does not, it plays " +
    "nothing.\n\n" +
    "The music uses the speaker's own connection, which may be metered."

/**
 * The renderer-direct switch, contributed into `:feature:settings`'s section slot.
 *
 * Task 7 wrote *"So it is a setting, default off, and when it is off the third outcome fires"* while
 * what existed was a `Boolean` constructor parameter hardcoded to `false`. The sentence was right
 * about the design and wrong about the tense: there was no persistence, no UI, and no way for a
 * user to reach it, while `CastRouter`'s failure message told them about a setting that did not
 * exist. This class is the half that was missing.
 *
 * **A `@Singleton` with an injected scope, not `rememberCoroutineScope()`.** A scope remembered by
 * the composable is cancelled when the composable leaves composition, so a user who taps the switch
 * and immediately navigates back can lose the write. That is harmless in one direction and not in
 * the other: losing a *turn it on* is a feature that did not switch on, and losing a *turn it off*
 * leaves a security decision in force that the user believes they revoked.
 */
@Singleton
class RendererDirectSection @Inject constructor(
  private val settings: CastSettings,
  @CastPickerScope private val scope: CoroutineScope,
) : SettingsSection {

  /**
   * Sparse, per [SettingsSection.order], so a later section can be placed either side of this one
   * without renumbering a module that has nothing to do with it.
   */
  override val order: Int = 200

  /**
   * [onNavigate] is ignored, and deliberately so: this section is a switch, not a way in. The
   * parameter exists for sections that open a screen of their own -- Plan 7's integrations row --
   * and a section with nowhere to go says so by not using it.
   */
  @Composable
  override fun Content(onNavigate: (NavKey) -> Unit) {
    // `initialValue = DEFAULT_ALLOW_RENDERER_DIRECT` and not `true`, obviously -- but stated
    // rather than assumed, because the first composition happens before DataStore has answered and
    // a screen that painted the switch **on** for one frame would be telling the user something
    // false about their own security posture.
    val allowed by settings.allowRendererDirect
      .collectAsStateWithLifecycle(initialValue = CastSettings.DEFAULT_ALLOW_RENDERER_DIRECT)

    RendererDirectSwitch(
      allowed = allowed,
      onAllowedChange = { chosen -> scope.launch { settings.setAllowRendererDirect(chosen) } },
    )
  }
}

/**
 * The stateless half, so the switch can be composed on a device with no DataStore and no Hilt graph
 * -- the same split `:feature:player`'s screens use.
 */
@Composable
internal fun RendererDirectSwitch(
  allowed: Boolean,
  onAllowedChange: (Boolean) -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm),
  ) {
    SwitchRow(
      title = RENDERER_DIRECT_TITLE,
      summary = RENDERER_DIRECT_SUMMARY,
      checked = allowed,
      onCheckedChange = onAllowedChange,
    )
    // In the plain text colour, above the quieter sentence before it, and not in `error`: nothing
    // has gone wrong, and a screen that is always red somewhere teaches people not to look.
    Text(text = RENDERER_DIRECT_WARNING, style = MaterialTheme.typography.bodyMedium)
    MoreAbout(about = RENDERER_DIRECT_TITLE, text = RENDERER_DIRECT_EXPLANATION)
  }
}
