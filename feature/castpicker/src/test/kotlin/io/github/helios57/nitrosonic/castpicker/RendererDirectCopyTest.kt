package io.github.helios57.nitrosonic.castpicker

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * A test about **copy**, because this copy is what makes a security decision informed. Turning the
 * switch on hands a speaker a URL that carries a Subsonic auth token which never expires. "Someone
 * shortened it" is a real way for that to go unsaid, and it breaks nothing else in the build.
 *
 * Each consequence is asserted separately, so a red names the one that went missing.
 */
class RendererDirectCopyTest {

  @Test
  fun `the warning beside the switch says whose login goes where`() {
    assertThat(RENDERER_DIRECT_WARNING).contains("your login", "home network")
  }

  @Test
  fun `the warning is short enough to be read by somebody reaching for the switch`() {
    assertThat(RENDERER_DIRECT_WARNING.length).isLessThan(120)
  }

  @Test
  fun `the sentence under the title says which way to leave it`() {
    // Risks without a recommendation leave the reader to infer one, and from a switch on a settings
    // screen people infer that it is normal to turn it on.
    assertThat(RENDERER_DIRECT_SUMMARY).startsWith("Leave this off")
  }

  @Test
  fun `the explanation says the speaker is handed the user's auth token`() {
    assertThat(RENDERER_DIRECT_EXPLANATION)
      .describedAs("consequence 1: the credential")
      .containsIgnoringCase("token")
  }

  @Test
  fun `the explanation says the token does not expire, which is what makes it a password`() {
    // The half a user cannot guess. "It carries a token" reads like a session cookie; the reason
    // this matters is that it is `md5(password + salt)` and it is good forever.
    assertThat(RENDERER_DIRECT_EXPLANATION)
      .describedAs("consequence 1, the half that makes it serious")
      .containsIgnoringCase("does not expire")
  }

  @Test
  fun `the explanation says speakers log the addresses they are given`() {
    // Why "hand it to a device you own" is not the end of the argument.
    assertThat(RENDERER_DIRECT_EXPLANATION)
      .describedAs("consequence 1, where the token ends up")
      .containsIgnoringCase("logs")
  }

  @Test
  fun `the explanation says the speaker has to trust the server's TLS certificate`() {
    // Spec section 6 claims the proxy *defers* the Let's Encrypt trust question rather than
    // eliminating it. This switch is where it comes back, and this sentence is where the user is
    // told so.
    assertThat(RENDERER_DIRECT_EXPLANATION)
      .describedAs("consequence 2: whose trust store decides")
      .containsIgnoringCase("TLS certificate")
  }

  @Test
  fun `the explanation says the bytes go over the speaker's own connection, which may be metered`() {
    assertThat(RENDERER_DIRECT_EXPLANATION)
      .describedAs("consequence 3: whose data plan pays")
      .containsIgnoringCase("metered")
  }

  @Test
  fun `the title names the speaker and the server, so the switch means something on its own`() {
    // "Direct streaming" says nothing about who is talking to whom.
    assertThat(RENDERER_DIRECT_TITLE).contains("speakers", "your server")
  }

  @Test
  fun `no string contains a URL, because this repository does not write one down`() {
    // A worked example is the obvious way to improve copy like this, and it is how a stream URL with
    // a credential in it gets committed. `://` rather than "http": talking about addresses is fine.
    for (text in listOf(
      RENDERER_DIRECT_TITLE,
      RENDERER_DIRECT_SUMMARY,
      RENDERER_DIRECT_WARNING,
      RENDERER_DIRECT_EXPLANATION,
    )) {
      assertThat(text).doesNotContain("://")
    }
    // The three Subsonic auth parameters, by name, in the shape they appear in a stream URL.
    assertThat(RENDERER_DIRECT_EXPLANATION).doesNotContain("&t=", "&s=", "&u=")
  }
}
