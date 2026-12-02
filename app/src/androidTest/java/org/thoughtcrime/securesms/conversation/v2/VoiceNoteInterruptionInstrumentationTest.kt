package org.thoughtcrime.securesms.conversation.v2

import android.Manifest
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.components.MicrophoneRecorderView
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.database.DraftTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.SignalActivityRule
import java.util.concurrent.TimeUnit

/** Verifies that a real conversation lifecycle interruption preserves a playable voice-note draft. */
@SdkSuppress(minSdkVersion = 28)
@RunWith(AndroidJUnit4::class)
class VoiceNoteInterruptionInstrumentationTest {
  @get:Rule val harness = SignalActivityRule(othersCount = 1, networkEnabled = false)

  @Before
  fun grantMicrophonePermission() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, Manifest.permission.RECORD_AUDIO)
  }

  @Test
  fun activityPauseSavesVoiceNoteDraftAndRestoresPreviewWithoutPlayback() {
    val recipient = Recipient.resolved(harness.others.single())
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(recipient)

    launchChat().use { scenario ->
      startAndLockRecording(scenario)
      SystemClock.sleep(1_500)

      // ConversationFragment.onPause -> InputPanel.onPause -> cancelAction(false) -> saveDraft().
      scenario.moveToState(Lifecycle.State.STARTED)
      await("voice-note draft row") {
        SignalDatabase.drafts.getDrafts(threadId).getDraftOfType(DraftTable.Draft.VOICE_NOTE)
      }

      val savedDraft = SignalDatabase.drafts.getDrafts(threadId).getDraftOfType(DraftTable.Draft.VOICE_NOTE)
      assertNotNull("Lifecycle interruption should persist a voice-note draft", savedDraft)
      val parsed = org.thoughtcrime.securesms.components.voice.VoiceNoteDraft.fromDraft(requireNotNull(savedDraft))
      assertTrue("Interrupted recording should contain data", parsed.size > 0)

      scenario.moveToState(Lifecycle.State.RESUMED)
      await("visible draft play control") {
        var ready = false
        scenario.onActivity { activity ->
          val play = activity.findViewById<View>(R.id.play)
          ready = play != null && play.visibility == View.VISIBLE && play.isEnabled
        }
        ready
      }

      onView(withId(R.id.voice_note_audio_view)).check(matches(isDisplayed()))
      onView(withId(R.id.play)).check { view, _ ->
        assertTrue("Preview playback control should be available", view.isEnabled)
        assertEquals(
          "Preview control label",
          view.context.getString(R.string.audio_view__play_pause_accessibility_description),
          view.contentDescription
        )
      }
      // Deliberately do not click play: the test verifies the preview control without outputting audio.
    }
  }

  private fun launchChat(): ActivityScenario<MainActivity> {
    val recipientId = harness.others.single()
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(recipientId))
    val conversationIntent = ConversationIntents.createBuilderSync(harness.context, recipientId, threadId).build()
    val scenario = harness.launchActivity<MainActivity>()
    scenario.onActivity { it.startActivity(conversationIntent) }
    InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    return scenario
  }

  private fun startAndLockRecording(scenario: ActivityScenario<MainActivity>) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    var mic: View? = null
    var recorder: MicrophoneRecorderView? = null
    scenario.onActivity { activity ->
      mic = activity.findViewById(R.id.quick_audio_toggle)
      recorder = activity.findViewById(R.id.recorder_view)
    }
    instrumentation.waitForIdleSync()

    val target = requireNotNull(mic)
    val location = IntArray(2)
    target.getLocationOnScreen(location)
    val x = location[0] + target.width / 2f
    val y = location[1] + target.height / 2f
    val lockY = y + target.resources.getDimensionPixelSize(R.dimen.recording_voice_lock_target) - target.height
    val downTime = SystemClock.uptimeMillis()
    instrumentation.sendPointerSync(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0))
    SystemClock.sleep(250)
    val moveTime = SystemClock.uptimeMillis()
    instrumentation.sendPointerSync(MotionEvent.obtain(downTime, moveTime, MotionEvent.ACTION_MOVE, x, lockY, 0))
    SystemClock.sleep(250)
    val upTime = SystemClock.uptimeMillis()
    instrumentation.sendPointerSync(MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, x, lockY, 0))
    instrumentation.waitForIdleSync()

    assertTrue("Mic gesture should enter locked recording mode", requireNotNull(recorder).isRecordingLocked)
  }

  private fun await(description: String, query: () -> Any?) {
    val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(20)
    var result = query()
    while (result == null && SystemClock.elapsedRealtime() < deadline) {
      SystemClock.sleep(100)
      result = query()
    }
    assertNotNull("Did not reach $description", result)
  }
}
