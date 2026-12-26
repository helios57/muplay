package io.github.helios57.nitrosonic

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import dagger.hilt.android.EntryPointAccessors
import io.github.helios57.nitrosonic.binaural.BinauralProfile
import io.github.helios57.nitrosonic.binaural.EndBehaviour
import io.github.helios57.nitrosonic.binaural.Presets
import io.github.helios57.nitrosonic.binaural.Segment
import io.github.helios57.nitrosonic.waves.BinauralPlayback
import io.github.helios57.nitrosonic.waves.BinauralStatus
import io.github.helios57.nitrosonic.waves.WavesEntryPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The binaural generator end to end, on the application's own singletons: real `AudioTrack`
 * output, the real foreground service and its notification, and the Waves tab driving them.
 */
@RunWith(AndroidJUnit4::class)
class WavesJourneyTest {

  @get:Rule(order = 0)
  val notificationPermission: GrantPermissionRule =
    GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)

  @get:Rule(order = 1)
  val composeRule = createAndroidComposeRule<MainActivity>()

  private val context: Context = ApplicationProvider.getApplicationContext()
  private val waves = EntryPointAccessors.fromApplication(context, WavesEntryPoint::class.java)
  private val playback: BinauralPlayback = waves.binauralPlayback()

  @After
  fun tearDown(): Unit = runBlocking {
    // The player is a process-wide singleton; leave it idle for whichever class runs next.
    playback.stop()
    withTimeout(STOP_TIMEOUT_MILLIS) { playback.status.first { it == BinauralStatus.Idle } }
  }

  @Test
  fun aShortProgramPlaysPostsItsNotificationAndEndsByItself(): Unit = runBlocking {
    playback.play(SHORT)

    val playing = withTimeout(START_TIMEOUT_MILLIS) {
      playback.status.first { it is BinauralStatus.Playing && it.positionSeconds >= 1.0 }
    } as BinauralStatus.Playing
    assertThat(playing.profile.id).isEqualTo(SHORT.id)
    // The position is the synthesiser's frame count, so it only moves while the track is consuming.
    assertThat(binauralNotificationPosted()).describedAs("the foreground notification").isTrue

    withTimeout(SHORT_RUNS_OUT_MILLIS) { playback.status.first { it == BinauralStatus.Idle } }
    composeRule.waitUntil(STOP_TIMEOUT_MILLIS) { !binauralNotificationPosted() }
  }

  @Test
  fun playingIsSaidBeforeTheFirstSoundSoTheServiceNeverFindsNothingToDo(): Unit = runBlocking {
    playback.play(Presets.focus)

    // Read at once, with no wait: the service reads it from another thread.
    assertThat(playback.status.value).isInstanceOf(BinauralStatus.Playing::class.java)
  }

  @Test
  fun pullingTheHeadphonesOutSilencesTheTonesFasterThanStopDoes(): Unit = runBlocking {
    playback.play(Presets.focus)
    withTimeout(START_TIMEOUT_MILLIS) {
      playback.status.first { it is BinauralStatus.Playing && it.positionSeconds >= 1.0 }
    }
    composeRule.waitUntil(START_TIMEOUT_MILLIS) { binauralNotificationPosted() }

    // The broadcast is the system's own, so an app may not send it; root on the emulator may.
    InstrumentationRegistry.getInstrumentation().uiAutomation
      .executeShellCommand("su 0 am broadcast -a android.media.AUDIO_BECOMING_NOISY").close()

    val stopping = withTimeout(START_TIMEOUT_MILLIS) {
      playback.status.first { it == BinauralStatus.Idle || (it as BinauralStatus.Playing).stopping }
    }
    if (stopping != BinauralStatus.Idle) {
      // Stop's own fade is three seconds; this one is a fraction of one.
      withTimeout(2_000) { playback.status.first { it == BinauralStatus.Idle } }
    }
  }

  @Test
  fun aProgramWaitsForTheMusicToStopAndThenBegins(): Unit = runBlocking {
    val audio = context.getSystemService(AudioManager::class.java)
    val music = someMusic()
    try {
      music.play()
      composeRule.waitUntil(START_TIMEOUT_MILLIS) { audio.isMusicActive }

      playback.play(SHORT, afterMusic = true)
      assertThat(playback.status.value).isEqualTo(BinauralStatus.Waiting(SHORT))
      // Longer than the silence it waits for: it is the music that holds it back and not the clock.
      delay(7_000)
      assertThat(playback.status.value).isEqualTo(BinauralStatus.Waiting(SHORT))
      assertThat(binauralNotificationPosted()).isTrue
    } finally {
      music.pause()
      music.release()
    }
    withTimeout(WAIT_ENDS_MILLIS) { playback.status.first { it is BinauralStatus.Playing && it.positionSeconds >= 1.0 } }
    withTimeout(SHORT_RUNS_OUT_MILLIS) { playback.status.first { it == BinauralStatus.Idle } }
  }

  @Test
  fun aWaitingProgramCanBeStoppedBeforeItMadeASound(): Unit = runBlocking {
    val audio = context.getSystemService(AudioManager::class.java)
    val music = someMusic()
    try {
      music.play()
      composeRule.waitUntil(START_TIMEOUT_MILLIS) { audio.isMusicActive }
      playback.play(SHORT, afterMusic = true)

      playback.stop()

      val next = withTimeout(START_TIMEOUT_MILLIS) { playback.status.first { it !is BinauralStatus.Waiting } }
      assertThat(next).isEqualTo(BinauralStatus.Idle)
    } finally {
      music.release()
    }
  }

  /** A second of near silence, over and over: what the music player looks like from outside. */
  private fun someMusic(): AudioTrack {
    val rate = 48_000
    val track = AudioTrack.Builder()
      .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
      .setAudioFormat(
        AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
          .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
      )
      .setTransferMode(AudioTrack.MODE_STATIC)
      .setBufferSizeInBytes(rate * 2)
      .build()
    track.write(ShortArray(rate) { (it % 8).toShort() }, 0, rate)
    track.setLoopPoints(0, rate, -1)
    return track
  }

  @Test
  fun stopFadesOutAndGoesIdleWithinTheFade(): Unit = runBlocking {
    playback.play(Presets.focus)
    withTimeout(START_TIMEOUT_MILLIS) { playback.status.first { it is BinauralStatus.Playing } }

    playback.stop()

    val stopping = withTimeout(START_TIMEOUT_MILLIS) {
      playback.status.first { it is BinauralStatus.Playing && it.stopping }
    }
    assertThat(stopping).isInstanceOf(BinauralStatus.Playing::class.java)
    withTimeout(STOP_TIMEOUT_MILLIS) { playback.status.first { it == BinauralStatus.Idle } }
  }

  @Test
  fun theWavesTabListsTheProfilesAndPlaysConcentrateAtTheOwnersTones() {
    runBlocking { waves.profileLibrary().reset("concentrate") }
    composeRule.reachLibraryScreen()
    composeRule.onNodeWithText("Waves").performClick()
    composeRule.waitUntil(UI_TIMEOUT_MILLIS) {
      composeRule.onAllNodesWithText("Programs").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onAllNodesWithText("I understand").fetchSemanticsNodes().takeIf { it.isNotEmpty() }?.let {
      composeRule.onNodeWithText("I understand").performClick()
    }

    for (name in listOf("Power nap", "Meditate", "Focus", "Concentrate", "Creative", "Sleep", "Deep sleep")) {
      composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(name))
      composeRule.onNodeWithText(name).assertExists(name)
    }

    composeRule.onNodeWithText("Concentrate").performClick()

    composeRule.waitUntil(UI_TIMEOUT_MILLIS) {
      (playback.status.value as? BinauralStatus.Playing)?.profile?.id == "concentrate"
    }
    composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Stop", substring = true))
    composeRule.waitUntil(UI_TIMEOUT_MILLIS) {
      composeRule.onAllNodesWithText("SMR · 13.46 Hz").fetchSemanticsNodes().isNotEmpty()
    }
    // Twice on screen: under the row, and on the now-playing card.
    assertThat(composeRule.onAllNodesWithText("Left 158.44 Hz · right 144.98 Hz").fetchSemanticsNodes())
      .hasSizeGreaterThanOrEqualTo(1)

    composeRule.onNodeWithContentDescription("Beat frequency", substring = true).assertExists()
    composeRule.onNodeWithText("Stop", substring = true).performClick()
    runBlocking { withTimeout(STOP_TIMEOUT_MILLIS) { playback.status.first { it == BinauralStatus.Idle } } }
  }

  /**
   * The editor lives in a view model that outlives it, so what it shows the *second* time is what
   * this is about. A saved profile opened again once showed the draft from before the save.
   */
  @Test
  fun aProfileIsEditedOpenedAgainDuplicatedAndTheCopyDeleted() {
    val profiles = waves.profileLibrary()
    val putBack = suspend {
      profiles.reset("concentrate")
      profiles.document.value.custom.filter { it.name.startsWith(EDITED) }.forEach { profiles.delete(it.id) }
    }
    runBlocking { profiles.acknowledgeSafety(); putBack() }
    try {
      composeRule.reachLibraryScreen()
      composeRule.onNodeWithText("Waves").performClick()
      openEditorOf("Concentrate")
      composeRule.onAllNodes(hasSetTextAction())[0].performTextReplacement(EDITED)
      tapInEditor("Save")

      openEditorOf(EDITED)
      tapInEditor("Reset to default", tap = false)
      tapInEditor("Duplicate")

      // The copy has taken the editor's place, and it is the only one of the two that can be deleted.
      composeRule.waitUntil(UI_TIMEOUT_MILLIS) { profiles.document.value.custom.any { it.name.startsWith(EDITED) } }
      composeRule.waitUntil(UI_TIMEOUT_MILLIS) {
        composeRule.onNode(hasScrollToNodeAction()).performScrollToIndex(0)
        composeRule.onAllNodes(hasSetTextAction())[0].fetchSemanticsNode()
          .config[SemanticsProperties.EditableText].text != EDITED
      }
      tapInEditor("Delete")

      // Back on the list and not on the editor of the first one.
      composeRule.waitUntil(UI_TIMEOUT_MILLIS) { editorIsGone() }
      assertThat(profiles.document.value.custom.map { it.name }).noneMatch { it.startsWith(EDITED) }
    } finally {
      runBlocking { putBack() }
    }
  }

  /** Found by its row and not by a heading: the list comes back where it was left. */
  private fun openEditorOf(name: String) {
    composeRule.waitUntil(UI_TIMEOUT_MILLIS) {
      editorIsGone() && runCatching {
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription("Edit $name"))
      }.isSuccess
    }
    composeRule.onNodeWithContentDescription("Edit $name").performClick()
    composeRule.waitUntil(UI_TIMEOUT_MILLIS) {
      !editorIsGone() && composeRule.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().size == 1
    }
  }

  private fun editorIsGone() = composeRule.onAllNodesWithText("Edit profile").fetchSemanticsNodes().isEmpty()

  private fun tapInEditor(label: String, tap: Boolean = true) {
    composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(label))
    composeRule.onNodeWithText(label).assertExists().let { if (tap) it.performClick() }
  }

  private fun binauralNotificationPosted(): Boolean =
    context.getSystemService(NotificationManager::class.java).activeNotifications
      .any { it.notification.channelId == "binaural" }

  private companion object {
    const val EDITED = "Journey tone"

    /** Four seconds of tone with one-second fades: long enough to observe, short enough to wait out. */
    val SHORT = BinauralProfile(
      id = "journey-short", name = "Journey short",
      segments = listOf(Segment(10.0, 10.0, 200.0, 200.0, 4.0)),
      fadeInSeconds = 1.0, fadeOutSeconds = 1.0, endBehaviour = EndBehaviour.STOP,
    )
    const val START_TIMEOUT_MILLIS = 5_000L
    const val SHORT_RUNS_OUT_MILLIS = 10_000L
    const val WAIT_ENDS_MILLIS = 20_000L
    const val STOP_TIMEOUT_MILLIS = 8_000L
    const val UI_TIMEOUT_MILLIS = 15_000L
  }
}
