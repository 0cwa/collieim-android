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
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.audio.AudioWaveFormGenerator
import org.thoughtcrime.securesms.components.MicrophoneRecorderView
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.database.DraftTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.recipients.Recipient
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
      startAndLockVoiceNoteRecording(scenario)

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
  fun sendingWhilePausedStoresAPlayableVoiceNote() {
    val threadId = localThreadId()
    val previousMessageCount = SignalDatabase.messages.getMessageCountForThread(threadId)
    launchChat().use { scenario ->
      val recordingStarted = startAndLockVoiceNoteRecording(scenario)
      SystemClock.sleep(1_500)
      clickVisibleRecorderControl(scenario, R.id.record_pause_resume)
      assertPaused(scenario, expected = true)
      val activeForMs = SystemClock.elapsedRealtime() - recordingStarted
      SystemClock.sleep(5_000)

      clickVisibleRecorderControl(scenario, R.id.send_button)
      waitForRecordingToStop(scenario)
      val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(15)
      while (SignalDatabase.messages.getMessageCountForThread(threadId) == previousMessageCount && SystemClock.elapsedRealtime() < deadline) {
        SystemClock.sleep(100)
      }

      assertEquals(previousMessageCount + 1, SignalDatabase.messages.getMessageCountForThread(threadId))
      val outgoing = SignalDatabase.messages.getConversationSnippet(threadId)
      assertTrue("Sending while paused should persist an outgoing message", outgoing.isOutgoing)
      val attachment = SignalDatabase.attachments.getAttachmentsForMessage(outgoing.id).single()
      assertTrue("Outgoing message should contain a nonempty voice note", attachment.voiceNote && attachment.size > 0)
      val context = InstrumentationRegistry.getInstrumentation().targetContext
      val durationMs = AudioWaveFormGenerator.generateWaveForm(context, requireNotNull(attachment.uri)).getDuration(TimeUnit.MILLISECONDS)
      assertTrue("Voice note should contain recorded audio and exclude the pause", durationMs in 1L..(activeForMs + 500))
    }
  }

  @Test
  fun cancelingWhilePausedDoesNotSaveOrSendARecording() {
    val threadId = localThreadId()
    val previousMessageCount = SignalDatabase.messages.getMessageCountForThread(threadId)
    launchChat().use { scenario ->
      startAndLockVoiceNoteRecording(scenario)
      onView(withId(R.id.record_pause_resume)).perform(click())
      assertPaused(scenario, expected = true)

      onView(withId(R.id.record_cancel)).perform(click())
      waitForRecordingToStop(scenario)
      onView(withId(R.id.record_pause_resume)).check { view, _ ->
        assertFalse("Pause control should be hidden after cancel", view.visibility == View.VISIBLE)
      }
    }

    assertEquals(previousMessageCount, SignalDatabase.messages.getMessageCountForThread(threadId))
    assertEquals(null, SignalDatabase.drafts.getDrafts(threadId).getDraftOfType(DraftTable.Draft.VOICE_NOTE))
  }

  private fun localThreadId(): Long =
    SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(harness.others.single()))

  private fun launchChat(): ActivityScenario<MainActivity> {
    val recipientId = harness.others.single()
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(recipientId))
    val conversationIntent = ConversationIntents.createBuilderSync(harness.context, recipientId, threadId).build()
    val scenario = harness.launchActivity<MainActivity>()
    scenario.onActivity { it.startActivity(conversationIntent) }
    return scenario
  }

  // Keep the duration test independent of Espresso waiting for the offline conversation to settle.
  private fun clickVisibleRecorderControl(scenario: ActivityScenario<MainActivity>, viewId: Int) {
    scenario.onActivity { activity ->
      val control = requireNotNull(activity.findViewById<View>(viewId))
      assertTrue("Recorder control should be visible and enabled", control.isShown && control.isEnabled)
      assertTrue("Recorder control should handle its click", control.performClick())
    }
  }

  private fun assertPaused(scenario: ActivityScenario<MainActivity>, expected: Boolean) {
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

  private fun waitForRecordingToStop(scenario: ActivityScenario<MainActivity>) {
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

/** Waits for the conversation composer, then drags the microphone past the lock target. */
internal fun startAndLockVoiceNoteRecording(scenario: ActivityScenario<MainActivity>): Long {
  val instrumentation = InstrumentationRegistry.getInstrumentation()
  val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(10)
  var target: VoiceNoteLockGesture? = null
  var composerState = "not yet inspected"
  while (target == null && SystemClock.elapsedRealtime() < deadline) {
    scenario.onActivity { activity ->
      val microphone = activity.findViewById<View>(R.id.quick_audio_toggle)
      val recorder = activity.findViewById<MicrophoneRecorderView>(R.id.recorder_view)
      composerState = "microphone present=${microphone != null}, shown=${microphone?.isShown}, laid out=${microphone?.isLaidOut}, recorder present=${recorder != null}"
      if (microphone != null && microphone.isShown && microphone.isLaidOut && microphone.width > 0 && microphone.height > 0 && recorder != null) {
        val location = IntArray(2)
        microphone.getLocationOnScreen(location)
        val x = location[0] + microphone.width / 2f
        val y = location[1] + microphone.height / 2f
        val lockY = y + microphone.resources.getDimensionPixelSize(R.dimen.recording_voice_lock_target) - microphone.height
        target = VoiceNoteLockGesture(x, y, lockY)
      }
    }
    if (target == null) SystemClock.sleep(100)
  }

  val gesture = checkNotNull(target) { "Voice-note composer did not finish laying out: $composerState" }
  val recordingStarted = SystemClock.elapsedRealtime()
  val downTime = SystemClock.uptimeMillis()
  instrumentation.sendPointerSync(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, gesture.x, gesture.y, 0))
  SystemClock.sleep(250)
  val moveTime = SystemClock.uptimeMillis()
  instrumentation.sendPointerSync(MotionEvent.obtain(downTime, moveTime, MotionEvent.ACTION_MOVE, gesture.x, gesture.lockY, 0))
  SystemClock.sleep(250)
  val upTime = SystemClock.uptimeMillis()
  instrumentation.sendPointerSync(MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, gesture.x, gesture.lockY, 0))

  scenario.onActivity { activity ->
    val recorder = activity.findViewById<MicrophoneRecorderView>(R.id.recorder_view)
    assertTrue("Mic gesture should enter locked recording mode", recorder.isRecordingLocked)
  }
  // Recording starts on AudioRecorder's executor after the view enters locked mode.
  SystemClock.sleep(750)
  return recordingStarted
}

private data class VoiceNoteLockGesture(val x: Float, val y: Float, val lockY: Float)
