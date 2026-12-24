package io.github.helios57.nitrosonic.settings

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OftenPlayedSectionTest {

  @get:Rule
  val composeRule = createComposeRule()

  private val control = object : OftenPlayedControl {
    override val state = MutableStateFlow(OftenPlayedState(enabled = true, songs = 0, bytes = 0))
    override val maxBytes = 1_000_000_000L
    var clears = 0

    override fun setEnabled(enabled: Boolean) {
      state.value = state.value.copy(enabled = enabled)
    }

    override fun clear() {
      clears++
      state.value = state.value.copy(songs = 0, bytes = 0)
    }
  }

  private fun show() = composeRule.setContent { OftenPlayedSection(control).Content(onNavigate = {}) }

  @Test
  fun theSwitchShowsAndChangesTheSetting() {
    show()

    composeRule.onNodeWithText(OFTEN_PLAYED_TITLE).assertIsOn().performClick()

    composeRule.onNodeWithText(OFTEN_PLAYED_TITLE).assertIsOff()
    assertThat(control.state.value.enabled).isFalse()
  }

  @Test
  fun whatTheSongsTakeUpIsShownEvenWhileItIsOff() {
    control.state.value = OftenPlayedState(enabled = false, songs = 12, bytes = 84_000_000)
    show()

    composeRule.onNodeWithText("12 songs on this phone, 84 MB").assertIsDisplayed()
  }

  /** One sentence is enough to decide by. The limit and the small print are there for who asks. */
  @Test
  fun theRestIsBehindAButtonThatOpensAndCloses() {
    show()
    composeRule.onNodeWithText(OFTEN_PLAYED_SUMMARY).assertIsDisplayed()
    composeRule.onNodeWithText("up to 1.0 GB", substring = true).assertDoesNotExist()

    composeRule.onNodeWithContentDescription(moreAboutDescription(OFTEN_PLAYED_TITLE)).performClick()
    composeRule.onNodeWithText("up to 1.0 GB", substring = true).assertIsDisplayed()

    composeRule.onNodeWithContentDescription(moreAboutDescription(OFTEN_PLAYED_TITLE, open = true))
      .performClick()
    composeRule.onNodeWithText("up to 1.0 GB", substring = true).assertDoesNotExist()
  }

  @Test
  fun clearingSaysThatNothingIsLeft() {
    control.state.value = OftenPlayedState(enabled = true, songs = 2, bytes = 10_000_000)
    show()

    composeRule.onNodeWithText(OFTEN_PLAYED_CLEAR_LABEL).performClick()

    composeRule.onNodeWithText(OFTEN_PLAYED_NONE).assertIsDisplayed()
    assertThat(control.clears).isEqualTo(1)
  }

  @Test
  fun theWholeRowIsBigEnoughToTap() {
    show()

    composeRule.onNodeWithText(OFTEN_PLAYED_TITLE).assertHeightIsAtLeast(48.dp)
  }
}
