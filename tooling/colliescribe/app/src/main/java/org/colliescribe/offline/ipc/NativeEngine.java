package org.colliescribe.offline.ipc;

import java.nio.ByteBuffer;

/** Only called by the isolated worker, with direct, read-only mapped inputs. */
final class NativeEngine {
  static { System.loadLibrary("colliescribe_engine"); }
  static native String transcribe(ByteBuffer asr, ByteBuffer vad, ByteBuffer audio);
  static native void cancel();
  private NativeEngine() {}
}
