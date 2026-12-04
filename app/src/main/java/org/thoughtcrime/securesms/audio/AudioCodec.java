package org.thoughtcrime.securesms.audio;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaRecorder;
import android.os.ParcelFileDescriptor;
import android.os.Process;

import org.signal.core.util.StreamUtil;
import org.signal.core.util.logging.Log;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;

public class AudioCodec implements Recorder {

  private static final String TAG = Log.tag(AudioCodec.class);

  private static final int    SAMPLE_RATE       = 44100;
  private static final int    SAMPLE_RATE_INDEX = 4;
  private static final int    CHANNELS          = 1;
  private static final int    BIT_RATE          = 32000;

  private final int         bufferSize;
  private final MediaCodec  mediaCodec;
  private final AudioRecord audioRecord;
  private final VoiceNoteAudioInput voiceNoteAudioInput;
  private final Object      lifecycleLock = new Object();

  private boolean running           = true;
  private boolean paused            = false;
  private boolean pauseAcknowledged = false;
  private boolean finished          = false;

  public AudioCodec() throws IOException {
    this(null);
  }

  public AudioCodec(AudioManager audioManager) throws IOException {
    this.bufferSize  = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
    this.audioRecord = createAudioRecord(this.bufferSize);
    this.mediaCodec  = createMediaCodec(this.bufferSize);

    this.mediaCodec.start();
    this.voiceNoteAudioInput = VoiceNoteAudioInput.preferBluetoothInput(audioRecord, audioManager);

    try {
      audioRecord.startRecording();
    } catch (Exception e) {
      Log.w(TAG, e);
      mediaCodec.release();
      if (voiceNoteAudioInput != null) {
        voiceNoteAudioInput.close();
      }
      audioRecord.release();
      throw new IOException(e);
    }
  }

  @Override
  public void start(ParcelFileDescriptor fileDescriptor) {
    Log.i(TAG, "Recording voice note using AudioCodec.");
    start(new ParcelFileDescriptor.AutoCloseOutputStream(fileDescriptor));
  }

  @Override
  public void pause() {
    synchronized (lifecycleLock) {
      if (!running || paused) {
        return;
      }

      paused            = true;
      pauseAcknowledged = false;
    }

    try {
      audioRecord.stop();
    } catch (IllegalStateException e) {
      Log.w(TAG, "AudioRecord was already stopped while pausing.", e);
    }

    synchronized (lifecycleLock) {
      while (running && !pauseAcknowledged && !finished) {
        waitOnLifecycleLock();
      }
    }
  }

  @Override
  public void resume() {
    synchronized (lifecycleLock) {
      if (!running || !paused) {
        return;
      }

      if (voiceNoteAudioInput != null) {
        voiceNoteAudioInput.refreshPreferredInput();
      }
      audioRecord.startRecording();
      paused            = false;
      pauseAcknowledged = false;
      lifecycleLock.notifyAll();
    }
  }

  @Override
  public void stop() {
    synchronized (lifecycleLock) {
      running = false;
      paused  = false;
      lifecycleLock.notifyAll();
    }

    try {
      audioRecord.stop();
    } catch (IllegalStateException e) {
      Log.w(TAG, "AudioRecord was already stopped while stopping.", e);
    }

    synchronized (lifecycleLock) {
      while (!finished) {
        waitOnLifecycleLock();
      }
    }
  }

  private void start(final OutputStream outputStream) {
    new Thread(new Runnable() {
      @Override
      public void run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
        MediaCodec.BufferInfo bufferInfo            = new MediaCodec.BufferInfo();
        byte[]                audioRecordData       = new byte[bufferSize];
        ByteBuffer[]          codecInputBuffers     = mediaCodec.getInputBuffers();
        ByteBuffer[][]        codecOutputBuffers    = { mediaCodec.getOutputBuffers() };
        PresentationTimestamp presentationTimestamp = new PresentationTimestamp();
        boolean               endOfStreamQueued     = false;
        boolean               endOfStreamWritten    = false;

        try {
          while (!endOfStreamWritten) {
            boolean shouldRead;

            synchronized (lifecycleLock) {
              while (running && paused) {
                pauseAcknowledged = true;
                lifecycleLock.notifyAll();
                waitOnLifecycleLock();
              }

              shouldRead = running;
            }

            if (shouldRead) {
              int length = audioRecord.read(audioRecordData, 0, audioRecordData.length);
              boolean stopRequested;
              boolean pauseRequested;

              synchronized (lifecycleLock) {
                stopRequested = !running;
                pauseRequested = running && paused;
              }

              if (length > 0) {
                // AudioRecord.stop() can unblock a read with valid PCM captured before the pause.
                // Keep those samples in the encoded stream, then acknowledge that capture stopped.
                queueCodecInput(mediaCodec, codecInputBuffers, audioRecordData, length, presentationTimestamp, 0);
              } else if (!pauseRequested && length < 0 && !stopRequested) {
                Log.w(TAG, "AudioRecord.read failed with code " + length);
              }

              if (pauseRequested) {
                synchronized (lifecycleLock) {
                  pauseAcknowledged = true;
                  lifecycleLock.notifyAll();
                }
              }

              if (stopRequested) {
                endOfStreamQueued = queueEndOfStream(mediaCodec, codecInputBuffers, presentationTimestamp);
              }
            } else if (!endOfStreamQueued) {
              endOfStreamQueued = queueEndOfStream(mediaCodec, codecInputBuffers, presentationTimestamp);
            }

            endOfStreamWritten = handleCodecOutput(mediaCodec, codecOutputBuffers, bufferInfo, outputStream);
          }
        } catch (IOException e) {
          Log.w(TAG, e);
        } finally {

          try {
            mediaCodec.stop();
          } catch (IllegalStateException ise) {
            Log.w(TAG, "mediaCodec stop failed.", ise);
          }

          try {
            audioRecord.stop();
          } catch (IllegalStateException ise) {
            Log.w(TAG, "audioRecord stop failed.", ise);
          }

          try {
            mediaCodec.release();
          } catch (IllegalStateException ise) {
            Log.w(TAG, "mediaCodec release failed. Probably already released.", ise);
          }

          if (voiceNoteAudioInput != null) {
            voiceNoteAudioInput.close();
          }

          audioRecord.release();

          StreamUtil.close(outputStream);
          setFinished();
        }
      }
    }, "signal-AudioCodec").start();
  }

  private void waitOnLifecycleLock() {
    try {
      lifecycleLock.wait();
    } catch (InterruptedException e) {
      Log.w(TAG, "Interrupted while waiting for the audio codec lifecycle.", e);
    }
  }

  private void setFinished() {
    synchronized (lifecycleLock) {
      running  = false;
      paused   = false;
      finished = true;
      lifecycleLock.notifyAll();
    }
  }

  private static void queueCodecInput(MediaCodec mediaCodec,
                                      ByteBuffer[] codecInputBuffers,
                                      byte[] audioRecordData,
                                      int length,
                                      PresentationTimestamp presentationTimestamp,
                                      int flags) {
    int codecInputBufferIndex = mediaCodec.dequeueInputBuffer(10 * 1000);

    if (codecInputBufferIndex >= 0) {
      ByteBuffer codecBuffer = codecInputBuffers[codecInputBufferIndex];
      codecBuffer.clear();
      if (length > 0) {
        codecBuffer.put(audioRecordData, 0, length);
      }
      mediaCodec.queueInputBuffer(codecInputBufferIndex, 0, length, presentationTimestamp.nextTimestampUs(length), flags);
    }
  }

  private static boolean queueEndOfStream(MediaCodec mediaCodec,
                                          ByteBuffer[] codecInputBuffers,
                                          PresentationTimestamp presentationTimestamp) {
    int codecInputBufferIndex = mediaCodec.dequeueInputBuffer(10 * 1000);
    if (codecInputBufferIndex < 0) {
      return false;
    }

    ByteBuffer codecBuffer = codecInputBuffers[codecInputBufferIndex];
    codecBuffer.clear();
    mediaCodec.queueInputBuffer(codecInputBufferIndex, 0, 0, presentationTimestamp.currentTimestampUs(), MediaCodec.BUFFER_FLAG_END_OF_STREAM);
    return true;
  }

  private boolean handleCodecOutput(MediaCodec mediaCodec,
                                    ByteBuffer[][] codecOutputBuffers,
                                    MediaCodec.BufferInfo bufferInfo,
                                    OutputStream outputStream)
      throws IOException
  {
    int codecOutputBufferIndex = mediaCodec.dequeueOutputBuffer(bufferInfo, 0);
    boolean endOfStream = false;

    while (codecOutputBufferIndex != MediaCodec.INFO_TRY_AGAIN_LATER) {
      if (codecOutputBufferIndex >= 0) {
        ByteBuffer encoderOutputBuffer = codecOutputBuffers[0][codecOutputBufferIndex];

        encoderOutputBuffer.position(bufferInfo.offset);
        encoderOutputBuffer.limit(bufferInfo.offset + bufferInfo.size);

        if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != MediaCodec.BUFFER_FLAG_CODEC_CONFIG && bufferInfo.size > 0) {
          byte[] header = createAdtsHeader(bufferInfo.size);


          outputStream.write(header);

          byte[] data = new byte[encoderOutputBuffer.remaining()];
          encoderOutputBuffer.get(data);
          outputStream.write(data);
        }

        endOfStream = (bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;

        encoderOutputBuffer.clear();

        mediaCodec.releaseOutputBuffer(codecOutputBufferIndex, false);
        if (endOfStream) {
          break;
        }
      }  else if (codecOutputBufferIndex== MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
        codecOutputBuffers[0] = mediaCodec.getOutputBuffers();
      }

      codecOutputBufferIndex = mediaCodec.dequeueOutputBuffer(bufferInfo, 0);
    }

    return endOfStream;
  }

  static final class PresentationTimestamp {
    private long inputSampleCount;

    long nextTimestampUs(int pcmByteCount) {
      long timestampUs = currentTimestampUs();
      inputSampleCount += pcmByteCount / (CHANNELS * Short.BYTES);
      return timestampUs;
    }

    long currentTimestampUs() {
      return inputSampleCount * 1_000_000L / SAMPLE_RATE;
    }
  }

  private byte[] createAdtsHeader(int length) {
    int    frameLength = length + 7;
    byte[] adtsHeader  = new byte[7];

    adtsHeader[0]  = (byte) 0xFF; // Sync Word
    adtsHeader[1]  = (byte) 0xF1; // MPEG-4, Layer (0), No CRC
    adtsHeader[2]  = (byte) ((MediaCodecInfo.CodecProfileLevel.AACObjectLC - 1) << 6);
    adtsHeader[2] |= (((byte) SAMPLE_RATE_INDEX) << 2);
    adtsHeader[2] |= (((byte) CHANNELS) >> 2);
    adtsHeader[3]  = (byte) (((CHANNELS & 3) << 6) | ((frameLength >> 11) & 0x03));
    adtsHeader[4]  = (byte) ((frameLength >> 3) & 0xFF);
    adtsHeader[5]  = (byte) (((frameLength & 0x07) << 5) | 0x1f);
    adtsHeader[6]  = (byte) 0xFC;

    return adtsHeader;
  }

  @SuppressLint("MissingPermission")
  private AudioRecord createAudioRecord(int bufferSize) {
    return new AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                           AudioFormat.CHANNEL_IN_MONO,
                           AudioFormat.ENCODING_PCM_16BIT, bufferSize * 10);
  }

  private MediaCodec createMediaCodec(int bufferSize) throws IOException {
    MediaCodec  mediaCodec  = MediaCodec.createEncoderByType("audio/mp4a-latm");
    MediaFormat mediaFormat = new MediaFormat();

    mediaFormat.setString(MediaFormat.KEY_MIME, "audio/mp4a-latm");
    mediaFormat.setInteger(MediaFormat.KEY_SAMPLE_RATE, SAMPLE_RATE);
    mediaFormat.setInteger(MediaFormat.KEY_CHANNEL_COUNT, CHANNELS);
    mediaFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, bufferSize);
    mediaFormat.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE);
    mediaFormat.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);

    try {
      mediaCodec.configure(mediaFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
    } catch (Exception e) {
      Log.w(TAG, e);
      mediaCodec.release();
      throw new IOException(e);
    }

    return mediaCodec;
  }

}
