package org.thoughtcrime.securesms.conversation.v2

import android.Manifest
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.components.MicrophoneRecorderView
import org.thoughtcrime.securesms.testing.SignalActivityRule
import java.util.concurrent.TimeUnit

/** Exercises the actual locked voice-note recorder and pause control against an offline local chat. */
@SdkSuppress(minSdkVersion = 28)
@RunWith(AndroidJUnit4::class)
class VoiceNoteRecordingPauseInstrumentationTest {
  @get:Rule val harness = SignalActivityRule(othersCount = 1, networkEnabled = false)

  @Before
  fun grantMicrophonePermission() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, Manifest.permission.RECORD_AUDIO)
  }

  @Test
  fun lockedRecordingCanPauseResumeAndSend() {
    launchChat().use { scenario ->
      startAndLockRecording(scenario)

      onView(withId(R.id.record_pause_resume)).perform(click())
      assertPaused(scenario, expected = true)
      assertControlDescription(R.string.CollieVoiceNoteRecording__resume)

      onView(withId(R.id.record_pause_resume)).perform(click())
      assertPaused(scenario, expected = false)
      assertControlDescription(R.string.CollieVoiceNoteRecording__pause)

      // Give MediaRecorder time to produce a non-empty local clip before completing the recording.
      SystemClock.sleep(1_200)
      onView(withId(R.id.send_button)).perform(click())
      waitForRecordingToStop(scenario)
    }
  }

  @Test
  fun lockedRecordingCanBeCanceledAfterPauseAndResume() {
    launchChat().use { scenario ->
      startAndLockRecording(scenario)
      onView(withId(R.id.record_pause_resume)).perform(click())
      assertPaused(scenario, expected = true)
      onView(withId(R.id.record_pause_resume)).perform(click())
      assertPaused(scenario, expected = false)

      onView(withId(R.id.record_cancel)).perform(click())
      waitForRecordingToStop(scenario)
      onView(withId(R.id.record_pause_resume)).check { view, _ ->
        assertFalse("Pause control should be hidden after cancel", view.visibility == View.VISIBLE)
      }
    }
  }

  private fun launchChat(): ActivityScenario<ConversationActivity> =
    harness.launchActivity {
      putExtra("recipient_id", harness.others.single().serialize())
    }

  /** Press the real mic, drag to the recorder's lock target, then release the pointer. */
  private fun startAndLockRecording(scenario: ActivityScenario<ConversationActivity>) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    var mic: View? = null
    var lockedRecorder: MicrophoneRecorderView? = null
    scenario.onActivity { activity ->
      mic = activity.findViewById(R.id.quick_audio_toggle)
      lockedRecorder = activity.findViewById(R.id.recorder_view)
    }
    instrumentation.waitForIdleSync()

    val target = requireNotNull(mic)
    val location = IntArray(2)
    target.getLocationOnScreen(location)
    val x = location[0] + target.width / 2f
    val y = location[1] + target.height / 2f
    val downTime = SystemClock.uptimeMillis()
    instrumentation.sendPointerSync(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0))
    SystemClock.sleep(250)
    val moveTime = SystemClock.uptimeMillis()
    // Move well beyond the configured upward lock threshold while preserving the original pointer stream.
    instrumentation.sendPointerSync(MotionEvent.obtain(downTime, moveTime, MotionEvent.ACTION_MOVE, x, y - target.height * 3f, 0))
    SystemClock.sleep(250)
    val upTime = SystemClock.uptimeMillis()
    instrumentation.sendPointerSync(MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, x, y - target.height * 3f, 0))
    instrumentation.waitForIdleSync()

    assertTrue("Mic gesture should enter locked recording mode", requireNotNull(lockedRecorder).isRecordingLocked)
    // Recording starts on AudioRecorder's executor after the view enters locked mode.
    SystemClock.sleep(750)
  }

  private fun assertPaused(scenario: ActivityScenario<ConversationActivity>, expected: Boolean) {
    scenario.onActivity { activity ->
      val recorder = activity.findViewById<MicrophoneRecorderView>(R.id.recorder_view)
      assertEquals("Recorder pause state", expected, recorder.isRecordingPaused)
    }
  }

  private fun assertControlDescription(stringId: Int) {
    onView(withId(R.id.record_pause_resume)).check { view, _ ->
      val expected = view.context.getString(stringId)
      assertEquals("Pause/resume accessible label", expected, view.contentDescription)
    }
  }

  private fun waitForRecordingToStop(scenario: ActivityScenario<ConversationActivity>) {
    val deadline = SystemClock.uptimeMillis() + TimeUnit.SECONDS.toMillis(10)
    var recording = true
    while (recording && SystemClock.uptimeMillis() < deadline) {
      scenario.onActivity { activity ->
        recording = activity.findViewById<MicrophoneRecorderView>(R.id.recorder_view).isRecording
      }
      if (recording) SystemClock.sleep(100)
    }
    assertFalse("Recording should finish after send/cancel", recording)
  }
}
