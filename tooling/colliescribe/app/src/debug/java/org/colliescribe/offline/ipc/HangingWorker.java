package org.colliescribe.offline.ipc;

import java.nio.ByteBuffer;

/** Debug-only uncooperative inference fixture for the worker watchdog. */
public final class HangingWorker extends TranscriptionWorker {
  @Override protected long inferenceTimeoutMillis() { return 1000L; }
  @Override protected String transcribeNative(ByteBuffer asr, ByteBuffer vad, ByteBuffer audio, IWorkerCallback callback) throws android.os.RemoteException {
    callback.onStarted();
    for (;;) {
      try { Thread.sleep(1000); } catch (InterruptedException ignored) { }
    }
  }
}
