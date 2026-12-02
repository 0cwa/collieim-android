package org.thoughtcrime.securesms.audio

import android.Manifest
import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import io.reactivex.rxjava3.core.Single
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.core.util.contentproviders.BlobProvider
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.components.voice.VoiceNoteDraft
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.testing.SignalActivityRule
import org.thoughtcrime.securesms.util.MediaUtil
import java.util.concurrent.TimeUnit

/** Exercises real recorder backends without launching playback or sending a message. */
@SdkSuppress(minSdkVersion = 28)
@RunWith(AndroidJUnit4::class)
class AudioRecorderPauseInstrumentationTest {
  @get:Rule val harness = SignalActivityRule(othersCount = 0, networkEnabled = false)

  private var foreground: ActivityScenario<MainActivity>? = null

  @Before
  fun openForegroundAppWithMicrophonePermission() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, Manifest.permission.RECORD_AUDIO)
    foreground = harness.launchActivity<MainActivity>()
  }

  @After
  fun closeForegroundApp() {
    foreground?.close()
  }

  private val context: Context
    get() = InstrumentationRegistry.getInstrumentation().targetContext

  @Test
  fun finalizedDurationExcludesLongPauseForBothRecorderBackends() {
    assertFinalizedAudio(resumeBeforeStop = true)
  }

  @Test
  fun bothRecorderBackendsCanFinalizePlayableAudioWhilePaused() {
    assertFinalizedAudio(resumeBeforeStop = false)
  }

  private fun assertFinalizedAudio(resumeBeforeStop: Boolean) {
    listOf(
      "MediaRecorderWrapper" to { MediaRecorderWrapper() as Recorder },
      "AudioCodec" to { AudioCodec() as Recorder }
    ).forEach { (name, createRecorder) ->
      val session = RecordingSession.start(context, createRecorder)
      try {
        SystemClock.sleep(1_500)
        session.recorder.pause()
        val pauseStarted = SystemClock.elapsedRealtime()
        SystemClock.sleep(5_000)
        val pausedForMs = SystemClock.elapsedRealtime() - pauseStarted
        if (resumeBeforeStop) {
          session.recorder.resume()
          SystemClock.sleep(1_500)
        }

        val uri = session.finish()
        AppDependencies.blobs.getStream(context, uri).use { audio ->
          assertTrue("$name should store audio data", audio.read() >= 0)
        }
        val durationMs = AudioWaveFormGenerator.generateWaveForm(context, uri).getDuration(TimeUnit.MILLISECONDS)
        assertTrue("$name should produce a non-empty recording (duration=$durationMs ms)", durationMs >= 1_000)
        assertTrue(
          "$name recording duration $durationMs ms should exclude the $pausedForMs ms pause",
          durationMs < pausedForMs
        )
      } finally {
        session.deleteBlob()
      }
    }
  }

  @Test
  fun productionAudioRecorderCanDiscardWhilePausedAndReleaseItsRecording() {
    listOf(
      "MediaRecorderWrapper" to true,
      "AudioCodec" to false
    ).forEach { (name, useMediaRecorderWrapper) ->
      val audioRecorder = AudioRecorder(context, null)
      try {
        // Do not subscribe: discard intentionally leaves the recording Single unresolved.
        val recording = audioRecorder.startRecording(useMediaRecorderWrapper)
        await(name, "recording snapshot") { audioRecorder.getCurrentRecordingSnapshot(recording) != null }
        val otherRecording = Single.never<VoiceNoteDraft>()
        assertNull("Another session must not see the active recording", audioRecorder.getCurrentRecordingSnapshot(otherRecording))
        SystemClock.sleep(1_500)
        audioRecorder.pauseRecording()
        SystemClock.sleep(5_000)
        audioRecorder.discardRecording()
        await(name, "discard to clear the active URI") { audioRecorder.currentRecordingSnapshot == null }
      } finally {
        audioRecorder.discardRecording()
      }
    }
  }

  private fun await(backend: String, description: String, condition: () -> Boolean) {
    val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(20)
    while (!condition() && SystemClock.elapsedRealtime() < deadline) {
      SystemClock.sleep(100)
    }
    assertTrue("$backend did not reach $description", condition())
  }

  private class RecordingSession private constructor(
    val recorder: Recorder,
    private val context: Context,
    private val blobUri: android.net.Uri,
    private val blobFuture: java.util.concurrent.Future<android.net.Uri>
  ) {
    private var stopped = false

    private fun stop() {
      if (!stopped) {
        stopped = true
        recorder.stop()
      }
    }

    fun finish(): android.net.Uri {
      stop()
      return blobFuture.get(30, TimeUnit.SECONDS)
    }

    fun deleteBlob() {
      if (!stopped) {
        runCatching { finish() }
      }
      if (!blobFuture.isCancelled && blobFuture.isDone) {
        val completedUri = runCatching { blobFuture.get(1, TimeUnit.SECONDS) }.getOrNull()
        if (completedUri != null) {
          AppDependencies.blobs.delete(context, completedUri)
          return
        }
      }
      AppDependencies.blobs.delete(context, blobUri)
    }

    companion object {
      fun start(context: Context, createRecorder: () -> Recorder): RecordingSession {
        val pipe = ParcelFileDescriptor.createPipe()
        val builder: BlobProvider.BlobBuilder = AppDependencies.blobs
          .forData(ParcelFileDescriptor.AutoCloseInputStream(pipe[0]), 0)
          .withMimeType(MediaUtil.AUDIO_AAC)
        val uri = builder.buildUriForDraftAttachment()
        val future = builder.createForDraftAttachmentAsync(context)
        val recorder = createRecorder()
        return try {
          recorder.start(pipe[1])
          RecordingSession(recorder, context, uri, future)
        } catch (failure: Throwable) {
          runCatching { pipe[1].close() }
          future.cancel(true)
          AppDependencies.blobs.delete(context, uri)
          throw failure
        }
      }
    }
  }
}
