package org.thoughtcrime.securesms.audio;

import android.content.Context;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.signal.core.util.ThreadUtil;
import org.signal.core.util.concurrent.SignalExecutors;
import org.signal.core.util.contentproviders.BlobProvider;
import org.signal.core.util.logging.Log;
import org.thoughtcrime.securesms.components.voice.VoiceNoteDraft;
import org.thoughtcrime.securesms.dependencies.AppDependencies;
import org.thoughtcrime.securesms.keyvalue.SignalStore;
import org.thoughtcrime.securesms.notifications.v2.InChatNotificationSoundSuppressor;
import org.thoughtcrime.securesms.util.MediaUtil;

import java.io.IOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.subjects.SingleSubject;

public class AudioRecorder {

  private static final String TAG = Log.tag(AudioRecorder.class);

  private static final ExecutorService executor = SignalExecutors.newCachedSingleThreadExecutor("signal-AudioRecorder", ThreadUtil.PRIORITY_UI_BLOCKING_THREAD);

  private final Context                   context;
  private final AudioRecordingHandler     uiHandler;
  private AudioRecorderFocusSession recordingFocusSession;

  private Recorder         recorder;
  private Future<Uri>      recordingUriFuture;
  private volatile Uri     recordingUri;
  private SingleSubject<VoiceNoteDraft> recordingSubject;

  public AudioRecorder(@NonNull Context context, @Nullable AudioRecordingHandler uiHandler) {
    this.context   = context;
    this.uiHandler = uiHandler;
  }

  public @NonNull Single<VoiceNoteDraft> startRecording() {
    return startRecording(Build.VERSION.SDK_INT >= 26);
  }

  public @NonNull Single<VoiceNoteDraft> startRecording(final boolean useMediaCodecWrapper) {
    Log.i(TAG, "startRecording(" + useMediaCodecWrapper + ")");

    final SingleSubject<VoiceNoteDraft> recordingSingle = SingleSubject.create();
    startRecordingInternal(useMediaCodecWrapper, recordingSingle, SignalStore.voiceNoteRecording().getShouldRequestAudioFocus());

    return recordingSingle;
  }

  private void startRecordingInternal(boolean useMediaRecorderWrapper, SingleSubject<VoiceNoteDraft> recordingSingle, boolean shouldRequestAudioFocus) {
    executor.execute(() -> {
      Log.i(TAG, "Running startRecording(" + useMediaRecorderWrapper + ") + " + Thread.currentThread().getId());
      try {
        if (recorder != null) {
          recordingSingle.onError(new IllegalStateException("We can only do one recording at a time!"));
          return;
        }

        ParcelFileDescriptor fds[] = ParcelFileDescriptor.createPipe();

        BlobProvider.BlobBuilder blobBuilder = AppDependencies.getBlobs()
                                                              .forData(new ParcelFileDescriptor.AutoCloseInputStream(fds[0]), 0)
                                                              .withMimeType(MediaUtil.AUDIO_AAC);

        recordingUri       = blobBuilder.buildUriForDraftAttachment();
        recordingUriFuture = blobBuilder.createForDraftAttachmentAsync(context);

        recorder = useMediaRecorderWrapper ? new MediaRecorderWrapper() : new AudioCodec();
        final AudioRecorderFocusManager[] focusManager = new AudioRecorderFocusManager[1];
        recordingFocusSession = new AudioRecorderFocusSession(
            shouldRequestAudioFocus,
            listener -> {
              focusManager[0] = AudioRecorderFocusManager.create(context, listener);
              return focusManager[0].requestAudioFocus();
            },
            () -> focusManager[0].abandonAudioFocus(),
            focusSession -> onAudioFocusLoss(focusSession)
        );
        Integer focusResult = recordingFocusSession.requestAudioFocus();
        if (focusResult != null && focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
          Log.w(TAG, "Could not gain audio focus. Received result code " + focusResult);
        }
        recorder.start(fds[1]);
        this.recordingSubject = recordingSingle;
        InChatNotificationSoundSuppressor.suppressNotification();
      } catch (IOException | RuntimeException e) {
        Log.w(TAG, e);
        recordingUriFuture = null;
        recorder = null;
        abandonRecordingAudioFocus();
        if (useMediaRecorderWrapper) {
          startRecordingInternal(false, recordingSingle, shouldRequestAudioFocus);
        } else {
          recordingSingle.onError(e);
        }
      }
    });
  }

  public void discardRecording() {
    Log.i(TAG, "cancelRecording()");
    executor.execute(() -> {
      if (recorder == null) {
        Log.e(TAG, "MediaRecorder was never initialized successfully!");
        return;
      }
      InChatNotificationSoundSuppressor.allowNotification();
      abandonRecordingAudioFocus();
      recorder.stop();
      recordingUriFuture.cancel(true);

      recordingSubject   = null;
      recorder           = null;
      recordingUriFuture = null;
      recordingUri       = null;
    });
  }

  public void stopRecording() {
    Log.i(TAG, "stopRecording()");

    executor.execute(() -> {
      if (recorder == null) {
        Log.e(TAG, "MediaRecorder was never initialized successfully!");
        return;
      }
      InChatNotificationSoundSuppressor.allowNotification();
      abandonRecordingAudioFocus();
      recorder.stop();

      try {
        Uri uri = recordingUriFuture.get();
        long size = MediaUtil.getMediaSize(context, uri);
        recordingSubject.onSuccess(new VoiceNoteDraft(uri, size));
      } catch (IOException | ExecutionException | InterruptedException ioe) {
        Log.w(TAG, ioe);
        recordingSubject.onError(ioe);
      }

      recordingSubject   = null;
      recorder           = null;
      recordingUriFuture = null;
      recordingUri       = null;
    });
  }

  private void onAudioFocusLoss(@NonNull AudioRecorderFocusSession focusSession) {
    if (recordingFocusSession != focusSession) {
      return;
    }

    if (uiHandler != null) {
      Log.i(TAG, "Audio focus change " + AudioManager.AUDIOFOCUS_LOSS + " stopping recording via UI handler.");
      uiHandler.onRecordCanceled(false);
    } else {
      Log.i(TAG, "Audio focus change " + AudioManager.AUDIOFOCUS_LOSS + " stopping recording.");
      stopRecording();
    }
  }

  private void abandonRecordingAudioFocus() {
    if (recordingFocusSession != null) {
      recordingFocusSession.abandonAudioFocus();
      recordingFocusSession = null;
    }
  }

  /**
   * Gets a snapshot of the current recording as a VoiceNoteDraft, without stopping the recording.
   * This can be used to periodically save drafts while recording is in progress.
   * Returns null if there is no active recording.
   */
  @Nullable
  public VoiceNoteDraft getCurrentRecordingSnapshot() {
    Uri currentUri = recordingUri;
    if (currentUri == null) {
      return null;
    }

    try {
      long size = MediaUtil.getMediaSize(context, currentUri);
      return new VoiceNoteDraft(currentUri, size);
    } catch (IOException e) {
      Log.w(TAG, "Error getting current recording snapshot", e);
      return null;
    }
  }
}
