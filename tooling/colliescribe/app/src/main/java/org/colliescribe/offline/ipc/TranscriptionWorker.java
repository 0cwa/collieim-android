package org.colliescribe.offline.ipc;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SharedMemory;
import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.concurrent.atomic.AtomicBoolean;

/** One session per isolated process. The broker owns all received inputs. */
public class TranscriptionWorker extends Service {
  private final AtomicBoolean started = new AtomicBoolean();
  private final AtomicBoolean stopped = new AtomicBoolean();

  private void requireBroker() {
    if (Binder.getCallingUid() != getApplicationInfo().uid) throw new SecurityException("Not the broker UID");
  }

  private void terminate() {
    if (!stopped.compareAndSet(false, true)) return;
    new Thread(() -> {
      try { Thread.sleep(2000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
      Process.killProcess(Process.myPid());
    }, "scribe-watchdog").start();
    try { NativeEngine.cancel(); } catch (LinkageError ignored) { }
  }

  private final IWorker.Stub binder = new IWorker.Stub() {
    @Override public int workerUid() { requireBroker(); return Process.myUid(); }
    @Override public void transcribe(SharedMemory audio, ParcelFileDescriptor asr, ParcelFileDescriptor vad, IWorkerCallback callback) {
      requireBroker();
      if (audio == null || asr == null || vad == null || callback == null || stopped.get() || !started.compareAndSet(false, true)) throw new IllegalStateException("Worker unavailable");
      try { callback.asBinder().linkToDeath(TranscriptionWorker.this::terminate, 0); }
      catch (android.os.RemoteException e) { terminate(); return; }
      new Thread(() -> {
        try { Thread.sleep(inferenceTimeoutMillis()); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        terminate();
      }, "scribe-deadline").start();
      new Thread(() -> {
        ByteBuffer mappedAudio = null;
        try (FileInputStream asrStream = new ParcelFileDescriptor.AutoCloseInputStream(asr);
             FileInputStream vadStream = new ParcelFileDescriptor.AutoCloseInputStream(vad);
             FileChannel asrChannel = asrStream.getChannel(); FileChannel vadChannel = vadStream.getChannel()) {
          if (audio.getSize() > 32 * 1024 * 1024 || asrChannel.size() > 40 * 1024 * 1024 || vadChannel.size() > 4 * 1024 * 1024) throw new IllegalArgumentException("Input exceeds limit");
          mappedAudio = audio.mapReadOnly();
          ByteBuffer asrMap = asrChannel.map(FileChannel.MapMode.READ_ONLY, 0, asrChannel.size());
          ByteBuffer vadMap = vadChannel.map(FileChannel.MapMode.READ_ONLY, 0, vadChannel.size());
          String result = transcribeNative(asrMap, vadMap, mappedAudio, callback);
          if (!stopped.get()) {
            if (result == null) callback.onError(); else callback.onResult(result);
          }
        } catch (Exception e) {
          try { if (!stopped.get()) callback.onError(); } catch (android.os.RemoteException ignored) { }
        } finally {
          if (mappedAudio != null) SharedMemory.unmap(mappedAudio);
          audio.close();
          terminate();
        }
      }, "scribe-inference").start();
    }
    @Override public void cancel() { requireBroker(); terminate(); }
  };

  @Override public IBinder onBind(Intent intent) { return binder; }
  @Override public boolean onUnbind(Intent intent) { terminate(); return false; }

  protected String transcribeNative(ByteBuffer asr, ByteBuffer vad, ByteBuffer audio, IWorkerCallback callback) throws android.os.RemoteException {
    callback.onStarted();
    return NativeEngine.transcribe(asr, vad, audio);
  }

  protected long inferenceTimeoutMillis() { return 30 * 60 * 1000L; }
}
