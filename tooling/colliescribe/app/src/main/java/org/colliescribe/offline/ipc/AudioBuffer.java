package org.colliescribe.offline.ipc;

import android.os.ParcelFileDescriptor;
import android.os.SharedMemory;
import android.system.ErrnoException;
import android.system.OsConstants;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/** Sequential, request-scoped compressed-audio transfer; no filesystem copy. */
final class AudioBuffer implements AutoCloseable {
  static final int LIMIT = 32 * 1024 * 1024;
  private final AtomicBoolean revoked = new AtomicBoolean();
  private final ParcelFileDescriptor source;

  AudioBuffer(ParcelFileDescriptor source) { this.source = source; }

  SharedMemory read() throws IOException {
    byte[] chunk = new byte[16384];
    byte[] data = new byte[LIMIT];
    int size = 0;
    SharedMemory memory = null;
    try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(source)) {
      int count;
      while (!revoked.get() && (count = input.read(chunk)) != -1) {
        if (count > LIMIT - size) throw new IOException("Audio exceeds limit");
        if (revoked.get()) throw new IOException("Audio revoked");
        System.arraycopy(chunk, 0, data, size, count);
        size += count;
      }
      if (revoked.get()) throw new IOException("Audio revoked");
      source.checkError();
      if (size == 0) throw new IOException("Empty audio");
      memory = SharedMemory.create("scribe-audio", size);
      ByteBuffer writable = memory.mapReadWrite();
      try { writable.put(data, 0, size); } finally { SharedMemory.unmap(writable); }
      if (!memory.setProtect(OsConstants.PROT_READ) || revoked.get()) throw new IOException("Audio revoked or sealing failed");
      SharedMemory result = memory;
      memory = null;
      return result;
    } catch (ErrnoException e) {
      throw new IOException("Cannot create audio buffer", e);
    } finally {
      Arrays.fill(chunk, (byte) 0);
      Arrays.fill(data, (byte) 0);
      if (memory != null) memory.close();
    }
  }

  @Override public void close() {
    revoked.set(true);
    try { source.close(); } catch (IOException ignored) { }
  }
}
