package org.thoughtcrime.securesms.conversation.v2

import android.Manifest
import android.content.Intent
import android.graphics.Rect
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.SignalActivityRule
import java.io.Closeable
import java.util.concurrent.TimeUnit

/** Exercises the actual locked voice-note recorder and pause control against an offline local chat. */
@SdkSuppress(minSdkVersion = 28)
@RunWith(AndroidJUnit4::class)
class VoiceNoteRecordingPauseInstrumentationTest {
  @get:Rule val harness = SignalActivityRule(othersCount = 1, networkEnabled = false)

  @Before
  fun grantMicrophonePermission() {
    assumeTrue("Requires TrailBlazer Beta voiceNoteRecordingPause", CollieFlags.voiceNoteRecordingPause)
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, Manifest.permission.RECORD_AUDIO)
  }

  @Test
  fun lockedRecordingCanPauseResumeAndSend() {
    withChat { activity ->
      startAndLockVoiceNoteRecording(requireStableTarget = true) { action -> onMain(activity, action) }

      clickVisibleRecorderControl(activity, R.id.record_pause_resume)
      assertPaused(activity, expected = true)
      assertControlDescription(activity, R.string.CollieVoiceNoteRecording__resume)
      assertPausedChrome(activity, paused = true)

      clickVisibleRecorderControl(activity, R.id.record_pause_resume)
      assertPaused(activity, expected = false)
      assertControlDescription(activity, R.string.CollieVoiceNoteRecording__pause)
      assertPausedChrome(activity, paused = false)

      // Give MediaRecorder time to produce a non-empty local clip before completing the recording.
      SystemClock.sleep(1_200)
      clickVisibleRecorderControl(activity, R.id.send_button)
      waitForRecordingToStop(activity)
    }
  }

  @Test
  fun sendingWhilePausedStoresAPlayableVoiceNote() {
    val threadId = localThreadId()
    val previousMessageCount = SignalDatabase.messages.getMessageCountForThread(threadId)
    withChat { activity ->
      val recordingStarted = startAndLockVoiceNoteRecording(requireStableTarget = true) { action -> onMain(activity, action) }
      SystemClock.sleep(1_500)
      clickVisibleRecorderControl(activity, R.id.record_pause_resume)
      assertPaused(activity, expected = true)
      val activeForMs = SystemClock.elapsedRealtime() - recordingStarted
      SystemClock.sleep(5_000)

      clickVisibleRecorderControl(activity, R.id.send_button)
      waitForRecordingToStop(activity)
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
      Log.i("VoiceNotePauseTest", "Decoded paused-send attachment: duration=$durationMs ms, active bound=${activeForMs + 500} ms")
    }
  }

  @Test
  fun cancelingWhilePausedDoesNotSaveOrSendARecording() {
    val threadId = localThreadId()
    val previousMessageCount = SignalDatabase.messages.getMessageCountForThread(threadId)
    withChat { activity ->
      startAndLockVoiceNoteRecording(requireStableTarget = true) { action -> onMain(activity, action) }
      clickVisibleRecorderControl(activity, R.id.record_pause_resume)
      assertPaused(activity, expected = true)

      clickVisibleRecorderControl(activity, R.id.record_cancel)
      waitForRecordingToStop(activity)
      onMain(activity) {
        assertFalse("Pause control should be hidden after cancel", it.findViewById<View>(R.id.record_pause_resume).isShown)
        assertFalse("Paused badge should be hidden after cancel", it.findViewById<View>(R.id.record_paused_badge).isShown)
      }
    }

    assertEquals(previousMessageCount, SignalDatabase.messages.getMessageCountForThread(threadId))
    assertEquals(null, SignalDatabase.drafts.getDrafts(threadId).getDraftOfType(DraftTable.Draft.VOICE_NOTE))
  }

  private fun localThreadId(): Long =
    SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(harness.others.single()))

  private fun withChat(test: (MainActivity) -> Unit) {
    val recipientId = harness.others.single()
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(recipientId))
    val conversationIntent = ConversationIntents.createBuilderSync(harness.context, recipientId, threadId).build()
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val monitor = ActivityLifecycleMonitorRegistry.getInstance()
    val context = harness.context
    context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(15)
    var resumed: MainActivity? = null
    while (resumed == null && SystemClock.elapsedRealtime() < deadline) {
      instrumentation.runOnMainSync {
        resumed = monitor.getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>().singleOrNull()
      }
      if (resumed == null) SystemClock.sleep(100)
    }
    val activity = checkNotNull(resumed) { "MainActivity did not resume for the recorder test" }
    Closeable { finishChat(activity) }.use {
      onMain(activity) { it.startActivity(conversationIntent) }
      test(activity)
    }
  }

  private fun finishChat(activity: MainActivity) {
    // The offline conversation can keep drawing while ActivityScenario.close waits for global idle.
    onMain(activity) { it.finish() }
    val teardownDeadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(10)
    var destroyed = false
    while (!destroyed && SystemClock.elapsedRealtime() < teardownDeadline) {
      onMain(activity) { destroyed = it.isDestroyed }
      if (!destroyed) SystemClock.sleep(100)
    }
    assertTrue("Recorder test activity did not finish", destroyed)
  }

  private fun onMain(activity: MainActivity, action: (MainActivity) -> Unit) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    var result: Result<Unit>? = null
    instrumentation.runOnMainSync { result = runCatching { action(activity) } }
    checkNotNull(result).getOrThrow()
  }

  private fun clickVisibleRecorderControl(activity: MainActivity, viewId: Int) {
    onMain(activity) {
      val control = requireNotNull(it.findViewById<View>(viewId))
      assertTrue("Recorder control should be visible and enabled", control.isShown && control.isEnabled)
      assertTrue("Recorder control should handle its click", control.performClick())
    }
  }

  private fun assertPaused(activity: MainActivity, expected: Boolean) {
    onMain(activity) {
      val recorder = it.findViewById<MicrophoneRecorderView>(R.id.recorder_view)
      assertEquals("Recorder pause state", expected, recorder.isRecordingPaused)
    }
  }

  private fun assertControlDescription(activity: MainActivity, stringId: Int) {
    onMain(activity) {
      val view = it.findViewById<View>(R.id.record_pause_resume)
      assertEquals("Pause/resume accessible label", it.getString(stringId), view.contentDescription)
    }
  }

  private fun assertPausedChrome(activity: MainActivity, paused: Boolean) {
    onMain(activity) {
      val button = it.findViewById<View>(R.id.record_pause_resume)
      val badge = it.findViewById<TextView>(R.id.record_paused_badge)
      val status = it.findViewById<TextView>(R.id.record_accessibility_status)
      val expectedStatus = it.getString(
        if (paused) R.string.CollieVoiceNoteRecording__paused else R.string.CollieVoiceNoteRecording__recording
      )
      assertEquals("Pause/resume selected state", paused, button.isSelected)
      assertEquals("Pause/resume state description", expectedStatus, ViewCompat.getStateDescription(button))
      assertEquals("Paused badge visibility", paused, badge.isShown)
      assertEquals("Live region recording status", expectedStatus, status.text.toString())
    }
  }

  private fun waitForRecordingToStop(activity: MainActivity) {
    val deadline = SystemClock.uptimeMillis() + TimeUnit.SECONDS.toMillis(10)
    var recording = true
    while (recording && SystemClock.uptimeMillis() < deadline) {
      onMain(activity) {
        recording = it.findViewById<MicrophoneRecorderView>(R.id.recorder_view).isRecording
      }
      if (recording) SystemClock.sleep(100)
    }
    assertFalse("Recording should finish after send/cancel", recording)
  }
}

/** Waits for the conversation composer, then drags the microphone past the lock target. */
internal fun startAndLockVoiceNoteRecording(requireStableTarget: Boolean = false, onActivity: ((MainActivity) -> Unit) -> Unit): Long {
  val instrumentation = InstrumentationRegistry.getInstrumentation()
  val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(10)
  var target: VoiceNoteLockGesture? = null
  var composerState = "not yet inspected"
  var previousTarget: VoiceNoteLockGesture? = null
  var unchangedReads = 0
  while (target == null && SystemClock.elapsedRealtime() < deadline) {
    onActivity { activity ->
      val microphone = activity.findViewById<View>(R.id.quick_audio_toggle)
      val recorder = activity.findViewById<MicrophoneRecorderView>(R.id.recorder_view)
      composerState = microphoneState(activity, microphone, recorder)
      var currentTarget: VoiceNoteLockGesture? = null
      if (microphone != null && microphone.isShown && microphone.isLaidOut && microphone.width > 0 && microphone.height > 0 && recorder != null) {
        val location = IntArray(2)
        microphone.getLocationOnScreen(location)
        val x = location[0] + microphone.width / 2f
        val y = location[1] + microphone.height / 2f
        val lockY = y + microphone.resources.getDimensionPixelSize(R.dimen.recording_voice_lock_target) - microphone.height
        val visibleBounds = Rect()
        if (!requireStableTarget || (activity.hasWindowFocus() && microphone.isAttachedToWindow && microphone.isEnabled &&
            microphone.getLocalVisibleRect(visibleBounds) && visibleBounds.contains(microphone.width / 2, microphone.height / 2))
        ) {
          currentTarget = VoiceNoteLockGesture(x, y, lockY)
        }
      }
      unchangedReads = if (currentTarget != null && currentTarget == previousTarget) unchangedReads + 1 else 0
      previousTarget = currentTarget
      if (!requireStableTarget || unchangedReads >= 3) {
        target = currentTarget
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

  onActivity { activity ->
    val recorder = activity.findViewById<MicrophoneRecorderView>(R.id.recorder_view)
    assertTrue("Mic gesture at $gesture should lock recording: ${microphoneState(activity, activity.findViewById(R.id.quick_audio_toggle), recorder)}", recorder.isRecordingLocked)
  }
  // Recording starts on AudioRecorder's executor after the view enters locked mode.
  SystemClock.sleep(750)
  return recordingStarted
}

private fun microphoneState(activity: MainActivity, microphone: View?, recorder: MicrophoneRecorderView?): String {
  val audioMode = activity.getSystemService(AudioManager::class.java)?.mode
  return "activity=${activity.localClassName}, windowFocus=${activity.hasWindowFocus()}, audioMode=$audioMode, " +
    "micAttached=${microphone?.isAttachedToWindow}, micShown=${microphone?.isShown}, micEnabled=${microphone?.isEnabled}, " +
    "micLaidOut=${microphone?.isLaidOut}, recording=${recorder?.isRecording}, locked=${recorder?.isRecordingLocked}"
}

private data class VoiceNoteLockGesture(val x: Float, val y: Float, val lockY: Float)
