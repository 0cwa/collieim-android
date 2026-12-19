package org.colliescribe.offline.ipc;

import android.test.InstrumentationTestCase;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.SharedMemory;
import android.system.OsConstants;
import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.colliescribe.ipc.v1.ITranscriptionCallback;
import org.colliescribe.ipc.v1.ITranscriptionService;

public final class NativeEngineTest extends InstrumentationTestCase {
  public void testAudioBufferSealsAndRevokes() throws Exception {
    ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
    try (java.io.OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
      output.write(new byte[] { 1, 2, 3 });
    }
    try (AudioBuffer transfer = new AudioBuffer(pipe[0]); SharedMemory audio = transfer.read()) {
      ByteBuffer bytes = audio.mapReadOnly();
      try { assertEquals(1, bytes.get()); assertEquals(2, bytes.get()); assertEquals(3, bytes.get()); }
      finally { SharedMemory.unmap(bytes); }
      try { audio.mapReadWrite(); fail("sealed audio allowed writable mapping"); }
      catch (android.system.ErrnoException expected) { }
    }
    ParcelFileDescriptor[] revokedPipe = ParcelFileDescriptor.createPipe();
    try (AudioBuffer revoked = new AudioBuffer(revokedPipe[0]); ParcelFileDescriptor writer = revokedPipe[1]) {
      revoked.close();
      try { revoked.read(); fail("revoked audio was readable"); }
      catch (java.io.IOException expected) { }
    }
  }

  public void testAudioBufferRejectsProducerFailure() throws Exception {
    ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createReliablePipe();
    java.io.OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]);
    output.write(new byte[] { 1, 2, 3 });
    pipe[1].closeWithError("fixture failure");
    try (AudioBuffer transfer = new AudioBuffer(pipe[0])) {
      try { transfer.read().close(); fail("partial audio was accepted"); }
      catch (java.io.IOException expected) { }
    }
  }

  public void testUntrustedCallerRejected() throws Exception {
    Context context = getInstrumentation().getTargetContext();
    CountDownLatch connected = new CountDownLatch(1);
    AtomicReference<ITranscriptionService> service = new AtomicReference<>();
    ServiceConnection connection = new ServiceConnection() {
      @Override public void onServiceConnected(ComponentName name, IBinder binder) { service.set(ITranscriptionService.Stub.asInterface(binder)); connected.countDown(); }
      @Override public void onServiceDisconnected(ComponentName name) { }
    };
    assertTrue(context.bindService(new Intent(context, TranscriptionService.class), connection, Context.BIND_AUTO_CREATE));
    try {
      assertTrue(connected.await(30, TimeUnit.SECONDS));
      ITranscriptionCallback callback = new ITranscriptionCallback.Stub() {
        @Override public void onReady(long challenge) { }
        @Override public void onResult(long generation, long id, String text) { }
        @Override public void onError(long generation, long id, int error) { }
      };
      try { service.get().handshake(1, callback); fail("untrusted caller accepted"); }
      catch (SecurityException expected) { }
    } finally { context.unbindService(connection); }
  }

  public void testCancelTerminatesWorker() throws Exception {
    Context context = getInstrumentation().getTargetContext();
    CountDownLatch connected = new CountDownLatch(1);
    CountDownLatch died = new CountDownLatch(1);
    AtomicReference<IBinder> binder = new AtomicReference<>();
    ServiceConnection connection = new ServiceConnection() {
      @Override public void onServiceConnected(ComponentName name, IBinder service) { binder.set(service); connected.countDown(); }
      @Override public void onServiceDisconnected(ComponentName name) { }
    };
    assertTrue(context.bindService(new Intent(context, TranscriptionWorker.class), connection, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT));
    try {
      assertTrue(connected.await(30, TimeUnit.SECONDS));
      binder.get().linkToDeath(died::countDown, 0);
      IWorker.Stub.asInterface(binder.get()).cancel();
      assertTrue("worker survived cancellation", died.await(15, TimeUnit.SECONDS));
    } finally { context.unbindService(connection); }
  }

}
