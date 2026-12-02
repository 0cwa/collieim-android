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
  fun sendingWhilePausedStoresAPlayableVoiceNote() {
    val threadId = localThreadId()
    val previousMessageCount = SignalDatabase.messages.getMessageCountForThread(threadId)
    launchChat().use { scenario ->
      startAndLockRecording(scenario)
      SystemClock.sleep(1_500)
      onView(withId(R.id.record_pause_resume)).perform(click())
      assertPaused(scenario, expected = true)
      val pauseStarted = SystemClock.elapsedRealtime()
      SystemClock.sleep(5_000)
      val pausedForMs = SystemClock.elapsedRealtime() - pauseStarted

      onView(withId(R.id.send_button)).perform(click())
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
      assertTrue("Voice note should contain recorded audio and exclude the pause", durationMs in 1L until pausedForMs)
    }
  }

  @Test
  fun cancelingWhilePausedDoesNotSaveOrSendARecording() {
    val threadId = localThreadId()
    val previousMessageCount = SignalDatabase.messages.getMessageCountForThread(threadId)
    launchChat().use { scenario ->
      startAndLockRecording(scenario)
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
    InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    return scenario
  }

  /** Press the real mic, drag to the recorder's lock target, then release the pointer. */
  private fun startAndLockRecording(scenario: ActivityScenario<MainActivity>) {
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
    val lockY = y + target.resources.getDimensionPixelSize(R.dimen.recording_voice_lock_target) - target.height
    val downTime = SystemClock.uptimeMillis()
    instrumentation.sendPointerSync(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0))
    SystemClock.sleep(250)
    val moveTime = SystemClock.uptimeMillis()
    // Move well beyond the configured upward lock threshold while preserving the original pointer stream.
    instrumentation.sendPointerSync(MotionEvent.obtain(downTime, moveTime, MotionEvent.ACTION_MOVE, x, lockY, 0))
    SystemClock.sleep(250)
    val upTime = SystemClock.uptimeMillis()
    instrumentation.sendPointerSync(MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, x, lockY, 0))
    instrumentation.waitForIdleSync()

    assertTrue("Mic gesture should enter locked recording mode", requireNotNull(lockedRecorder).isRecordingLocked)
    // Recording starts on AudioRecorder's executor after the view enters locked mode.
    SystemClock.sleep(750)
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
