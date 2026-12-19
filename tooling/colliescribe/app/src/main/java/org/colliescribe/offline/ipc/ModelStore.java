package org.colliescribe.offline.ipc;

import android.content.Context;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Opens preinstalled private artifacts; installation and receipts are not implemented. */
final class ModelStore {
  private final File directory;
  ModelStore(Context context) { directory = new File(context.getNoBackupFilesDir(), ModelPolicy.PACK_ID); }

  ParcelFileDescriptor openAsr() throws IOException { return open("asr.gz", ModelPolicy.ASR_SIZE, ModelPolicy.ASR_SHA256); }
  ParcelFileDescriptor openVad() throws IOException { return open("vad.gz", ModelPolicy.VAD_SIZE, ModelPolicy.VAD_SHA256); }

  private ParcelFileDescriptor open(String name, long expectedSize, String expectedHash) throws IOException {
    ParcelFileDescriptor fd = ParcelFileDescriptor.open(new File(directory, name), ParcelFileDescriptor.MODE_READ_ONLY);
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      long size = 0;
      try (FileInputStream input = new ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd.getFileDescriptor()))) {
        byte[] buffer = new byte[16384];
        int count;
        while ((count = input.read(buffer)) != -1) {
          size += count;
          if (size > expectedSize) throw new IOException("Model length mismatch");
          digest.update(buffer, 0, count);
        }
      }
      StringBuilder hex = new StringBuilder(64);
      for (byte b : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", b & 0xff));
      if (size != expectedSize || !expectedHash.equals(hex.toString())) throw new IOException("Model verification failed");
      return fd;
    } catch (IOException | NoSuchAlgorithmException | RuntimeException e) {
      fd.close();
      throw new IOException("Cannot open trusted model", e);
    }
  }
}
