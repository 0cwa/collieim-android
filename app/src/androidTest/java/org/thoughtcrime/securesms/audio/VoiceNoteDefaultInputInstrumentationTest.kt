package org.thoughtcrime.securesms.audio

import android.Manifest
import android.media.AudioManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.thoughtcrime.securesms.conversation.v2.ConversationActivity
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.testing.SignalActivityRule
import java.util.concurrent.TimeUnit

@SdkSuppress(minSdkVersion = 28)
@RunWith(AndroidJUnit4::class)
class VoiceNoteDefaultInputInstrumentationTest {
  @get:Rule val harness = SignalActivityRule(othersCount = 1, networkEnabled = false)

  @Test
  fun ordinaryVoiceRecordingWorksWithoutAHeadset() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val audioManager = requireNotNull(context.getSystemService(AudioManager::class.java))
    val connectedInputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
    assertNull("This test requires no connected Bluetooth microphone", VoiceNoteAudioInput.findBluetoothInput(connectedInputs))
    instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)

    val scenario = harness.launchActivity<ConversationActivity> {
      putExtra("recipient_id", harness.others.single().serialize())
    }
    scenario.use {
      for (preferMediaRecorder in listOf(true, false)) {
        val recorder = AudioRecorder(context, null)
        try {
          val result = recorder.startRecording(preferMediaRecorder)
          SystemClock.sleep(2_000)
          recorder.stopRecording()
          val draft = result.timeout(20, TimeUnit.SECONDS).blockingGet()
          try {
            assertTrue("Default input should produce a nonempty voice note", draft.size > 0)
            val duration = AudioWaveFormGenerator.generateWaveForm(context, draft.uri).getDuration(TimeUnit.MILLISECONDS)
            assertTrue("Default input should produce decodable audio", duration > 0)
          } finally {
            AppDependencies.blobs.delete(context, draft.uri)
          }
        } finally {
          if (recorder.currentRecordingSnapshot != null) {
            recorder.discardRecording()
          }
        }
      }
    }
  }
}
