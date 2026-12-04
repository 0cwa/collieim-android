package org.thoughtcrime.securesms.audio;

import android.media.AudioManager;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import org.signal.core.util.StreamUtil;
import org.signal.core.util.logging.Log;

import java.io.IOException;

/**
 * Wrap Android's {@link MediaRecorder} for use with voice notes.
 */
public class MediaRecorderWrapper implements Recorder {

  private static final String TAG = Log.tag(MediaRecorderWrapper.class);

  private static final int    SAMPLE_RATE       = 44100;
  private static final int    CHANNELS          = 1;
  private static final int    BIT_RATE          = 32000;

  private MediaRecorder recorder = null;
  private final AudioManager audioManager;
  private VoiceNoteAudioInput voiceNoteAudioInput;

  private ParcelFileDescriptor outputFileDescriptor;

  public MediaRecorderWrapper() {
    this(null);
  }

  public MediaRecorderWrapper(AudioManager audioManager) {
    this.audioManager = audioManager;
  }

  @Override
  public void start(ParcelFileDescriptor fileDescriptor) throws IOException {
    Log.i(TAG, "Recording voice note using MediaRecorderWrapper.");
    this.outputFileDescriptor = fileDescriptor;

    recorder = new MediaRecorder();

    try {
      recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
      recorder.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS);
      recorder.setOutputFile(fileDescriptor.getFileDescriptor());
      recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
      recorder.setAudioSamplingRate(getSampleRate());
      recorder.setAudioEncodingBitRate(BIT_RATE);
      recorder.setAudioChannels(CHANNELS);
      recorder.prepare();
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        voiceNoteAudioInput = VoiceNoteAudioInput.preferBluetoothInput(recorder, audioManager);
      }
      recorder.start();
    } catch (RuntimeException e) {
      Log.w(TAG, "Unable to start recording", e);
      recorder.release();
      recorder = null;
      closeAudioInput();
      StreamUtil.close(outputFileDescriptor);
      outputFileDescriptor = null;
      throw new IOException(e);
    }
  }

  @Override
  public void stop() {
    if (recorder == null) {
      return;
    }

    try {
      recorder.stop();
    } catch (RuntimeException e) {
      if (e.getClass() != RuntimeException.class) {
        throw e;
      } else {
        Log.d(TAG, "Recording stopped with no data captured.");
      }
    } finally {
      closeAudioInput();
      recorder.release();
      recorder = null;
      StreamUtil.close(outputFileDescriptor);
      outputFileDescriptor = null;
    }
  }

  @Override
  public void pause() {
    if (recorder != null) {
      recorder.pause();
    }
  }

  @Override
  public void resume() {
    if (recorder != null) {
      if (voiceNoteAudioInput != null) {
        voiceNoteAudioInput.refreshPreferredInput();
      }
      recorder.resume();
    }
  }

  private void closeAudioInput() {
    if (voiceNoteAudioInput != null) {
      voiceNoteAudioInput.close();
      voiceNoteAudioInput = null;
    }
  }

  private static int getSampleRate() {
    if ("Xiaomi".equals(Build.MANUFACTURER)) {
      // Recordings sound robotic with the standard sample rate.
      switch(Build.MODEL) {
        case "Mi 9T":
          return 44000;
        case "Mi 9T Pro":
          return 32000;
        default:
      }
    }
    return SAMPLE_RATE;
  }
}
