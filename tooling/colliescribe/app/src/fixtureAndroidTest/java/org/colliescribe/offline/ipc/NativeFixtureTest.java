package org.colliescribe.offline.ipc;

import android.test.InstrumentationTestCase;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.SharedMemory;
import android.system.OsConstants;
import java.io.File;
import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.colliescribe.ipc.v1.ITranscriptionCallback;
import org.colliescribe.ipc.v1.ITranscriptionService;

/** Included only with -PscribeFixtures=true. */
public final class NativeFixtureTest extends InstrumentationTestCase {
  private ByteBuffer map(String name) throws Exception {
    File input = new File(getInstrumentation().getTargetContext().getExternalFilesDir(null), name);
    try (FileInputStream stream = new FileInputStream(input); FileChannel channel = stream.getChannel()) {
      return channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size());
    }
  }

  public void testPublicSample() throws Exception {
    String transcript = NativeEngine.transcribe(map("en-es-it-pt.tzf.gz"), map("silero_vad.onnx.gz"), map("speech.aac"));
    assertNotNull(transcript);
    assertTrue(transcript.toLowerCase(java.util.Locale.ROOT).contains("country"));
  }

  public void testReplacementCannotAddressRetiringSession() throws Exception {
    CountDownLatch releasing = new CountDownLatch(1);
    CountDownLatch allowRelease = new CountDownLatch(1);
    CountDownLatch oldClosed = new CountDownLatch(1);
    CountDownLatch newClosed = new CountDownLatch(1);
    AtomicReference<Throwable> failure = new AtomicReference<>();
    class FixtureService extends TranscriptionService {
      void attach(Context context) { attachBaseContext(context); }
      @Override void authenticate() { } // Local lifecycle fixture; authorization is tested separately.
      @Override void beforeSessionRelease() {
        releasing.countDown();
        try { allowRelease.await(30, TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
      }
    }
    FixtureService fixture = new FixtureService();
    fixture.attach(getInstrumentation().getTargetContext());
    ITranscriptionService service = ITranscriptionService.Stub.asInterface(fixture.onBind(new Intent()));
    ITranscriptionCallback callback = new ITranscriptionCallback.Stub() {
      @Override public void onReady(long challenge) { }
      @Override public void onResult(long generation, long id, String text) { fail("empty audio returned text"); }
      @Override public void onError(long generation, long id, int error) { }
    };
    long old = service.handshake(23, callback);
    service.confirmHandshake(23, old, callback);
    ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
    pipe[1].close();
    assertEquals(1, service.transcribe(old, 1, pipe[0], "audio/aac", callback));
    assertTrue(releasing.await(30, TimeUnit.SECONDS));
    Thread closeOld = new Thread(() -> {
      try { service.closeHandshake(old, callback); } catch (Throwable t) { failure.set(t); }
      finally { oldClosed.countDown(); }
    });
    Thread closeNew = null;
    try {
      closeOld.start();
      long replacement = 0;
      long deadline = android.os.SystemClock.elapsedRealtime() + 30000;
      while (replacement == 0 && android.os.SystemClock.elapsedRealtime() < deadline) {
        try { replacement = service.handshake(23, callback); } catch (SecurityException e) { Thread.yield(); }
      }
      assertTrue("replacement handshake unavailable", replacement > 0);
      service.confirmHandshake(23, replacement, callback);
      assertEquals("old cleanup was not held", 1, oldClosed.getCount());
      try { service.cancel(replacement, 1, callback); fail("replacement cancelled old session"); }
      catch (IllegalStateException expected) { }
      final long current = replacement;
      closeNew = new Thread(() -> {
        try { service.closeHandshake(current, callback); } catch (Throwable t) { failure.set(t); }
        finally { newClosed.countDown(); }
      });
      closeNew.start();
      assertTrue("replacement close waited for old session", newClosed.await(5, TimeUnit.SECONDS));
      assertEquals(1, oldClosed.getCount());
    } finally {
      allowRelease.countDown();
      closeOld.join(30000);
      if (closeNew != null) closeNew.join(30000);
    }
    assertEquals(0, oldClosed.getCount());
    assertNull(failure.get());
  }

  public void testCancelWaitsForPendingWorkerConnection() throws Exception {
    Context target = getInstrumentation().getTargetContext();
    CountDownLatch intercepted = new CountDownLatch(1);
    CountDownLatch allowConnection = new CountDownLatch(1);
    CountDownLatch died = new CountDownLatch(1);
    AtomicReference<IBinder> observedWorker = new AtomicReference<>();
    java.util.concurrent.atomic.AtomicBoolean firstAliveAtReturn = new java.util.concurrent.atomic.AtomicBoolean(true);
    java.util.concurrent.atomic.AtomicBoolean secondAliveAtReturn = new java.util.concurrent.atomic.AtomicBoolean(true);
    CountDownLatch cancelDone = new CountDownLatch(1);
    CountDownLatch secondDone = new CountDownLatch(1);
    CountDownLatch secondStarted = new CountDownLatch(1);
    AtomicReference<Throwable> cancelFailure = new AtomicReference<>();
    AtomicReference<Throwable> secondFailure = new AtomicReference<>();
    Context delayed = new ContextWrapper(target) {
      ServiceConnection forwarding;
      @Override public boolean bindService(Intent intent, ServiceConnection connection, int flags) {
        forwarding = new ServiceConnection() {
          @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            observedWorker.set(binder);
            try { binder.linkToDeath(died::countDown, 0); } catch (android.os.RemoteException e) { died.countDown(); }
            intercepted.countDown();
            new Thread(() -> {
              try { if (allowConnection.await(30, TimeUnit.SECONDS)) connection.onServiceConnected(name, binder); }
              catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }).start();
          }
          @Override public void onServiceDisconnected(ComponentName name) { connection.onServiceDisconnected(name); }
        };
        return super.bindService(intent, forwarding, flags);
      }
      @Override public void unbindService(ServiceConnection ignored) { super.unbindService(forwarding); }
    };
    File directory = target.getExternalFilesDir(null);
    try (ParcelFileDescriptor source = ParcelFileDescriptor.open(new File(directory, "speech.aac"), ParcelFileDescriptor.MODE_READ_ONLY)) {
      ITranscriptionCallback callback = new ITranscriptionCallback.Stub() {
        @Override public void onReady(long challenge) { }
        @Override public void onResult(long generation, long id, String text) { fail("cancelled session published text"); }
        @Override public void onError(long generation, long id, int error) { }
      };
      TranscriptionSession session = new TranscriptionSession(delayed, 1, 1, android.os.Process.myUid(), source, callback, () -> { }, () -> { });
      session.start();
      assertTrue(intercepted.await(30, TimeUnit.SECONDS));
      new Thread(() -> {
        try { session.cancel(); firstAliveAtReturn.set(observedWorker.get().isBinderAlive()); } catch (Throwable t) { cancelFailure.set(t); }
        finally { cancelDone.countDown(); }
      }).start();
      assertTrue(session.terminationRequested.await(30, TimeUnit.SECONDS));
      new Thread(() -> {
        secondStarted.countDown();
        try { session.cancel(); secondAliveAtReturn.set(observedWorker.get().isBinderAlive()); } catch (Throwable t) { secondFailure.set(t); }
        finally { secondDone.countDown(); }
      }).start();
      assertTrue(secondStarted.await(30, TimeUnit.SECONDS));
      allowConnection.countDown();
      assertTrue(cancelDone.await(30, TimeUnit.SECONDS));
      assertTrue(secondDone.await(30, TimeUnit.SECONDS));
      assertNull(cancelFailure.get());
      assertNull(secondFailure.get());
      assertFalse("first cancel returned while worker lived", firstAliveAtReturn.get());
      assertFalse("second cancel returned while worker lived", secondAliveAtReturn.get());
      assertEquals("cancel acknowledged before worker death", 0, died.getCount());
    } finally { allowConnection.countDown(); }
  }

  public void testMissingConnectionFencedBeforeReleasingSlot() throws Exception {
    Context target = getInstrumentation().getTargetContext();
    AtomicReference<ServiceConnection> pending = new AtomicReference<>();
    CountDownLatch bound = new CountDownLatch(1);
    CountDownLatch released = new CountDownLatch(1);
    java.util.concurrent.atomic.AtomicInteger handoffs = new java.util.concurrent.atomic.AtomicInteger();
    java.util.concurrent.atomic.AtomicInteger errors = new java.util.concurrent.atomic.AtomicInteger();
    java.util.concurrent.atomic.AtomicInteger errorCode = new java.util.concurrent.atomic.AtomicInteger();
    Context missing = new ContextWrapper(target) {
      @Override public boolean bindService(Intent intent, ServiceConnection connection, int flags) {
        pending.set(connection); bound.countDown(); return true;
      }
      @Override public void unbindService(ServiceConnection connection) { }
    };
    IWorker late = new IWorker.Stub() {
      @Override public int workerUid() { return 99000; }
      @Override public void transcribe(SharedMemory audio, ParcelFileDescriptor asr, ParcelFileDescriptor vad, IWorkerCallback callback) { handoffs.incrementAndGet(); }
      @Override public void cancel() { }
    };
    ITranscriptionCallback callback = new ITranscriptionCallback.Stub() {
      @Override public void onReady(long challenge) { }
      @Override public void onResult(long generation, long id, String text) { fail("fenced session published text"); }
      @Override public void onError(long generation, long id, int error) { errorCode.set(error); errors.incrementAndGet(); }
    };
    try (ParcelFileDescriptor source = ParcelFileDescriptor.open(new File(target.getExternalFilesDir(null), "speech.aac"), ParcelFileDescriptor.MODE_READ_ONLY)) {
      TranscriptionSession session = new TranscriptionSession(missing, 1, 1, android.os.Process.myUid(), source, callback, released::countDown, () -> { });
      session.start();
      assertTrue(bound.await(30, TimeUnit.SECONDS));
      assertTrue("missing connection did not time out", released.await(20, TimeUnit.SECONDS));
      try { session.cancel(); fail("unobserved worker death was acknowledged"); }
      catch (IllegalStateException expected) { }
      assertEquals(1, errors.get());
      assertEquals("unconfirmed teardown must be explicit", 3, errorCode.get());
      pending.get().onServiceConnected(new ComponentName(target, TranscriptionWorker.class), late.asBinder());
      assertEquals("late worker received input", 0, handoffs.get());
    }
  }

  public void testWatchdogKillsUncooperativeInference() throws Exception {
    Context context = getInstrumentation().getTargetContext();
    CountDownLatch connected = new CountDownLatch(1);
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch died = new CountDownLatch(1);
    AtomicReference<IBinder> binder = new AtomicReference<>();
    ServiceConnection connection = new ServiceConnection() {
      @Override public void onServiceConnected(ComponentName name, IBinder service) { binder.set(service); connected.countDown(); }
      @Override public void onServiceDisconnected(ComponentName name) { }
    };
    assertTrue(context.bindService(new Intent(context, HangingWorker.class), connection, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT));
    try {
      assertTrue(connected.await(30, TimeUnit.SECONDS));
      binder.get().linkToDeath(died::countDown, 0);
      ByteBuffer input = map("speech.aac");
      SharedMemory audio = SharedMemory.create("speech", input.remaining());
      try {
        ByteBuffer writable = audio.mapReadWrite();
        writable.put(input);
        SharedMemory.unmap(writable);
        assertTrue(audio.setProtect(OsConstants.PROT_READ));
        File directory = context.getExternalFilesDir(null);
        IWorkerCallback callback = new IWorkerCallback.Stub() {
          @Override public void onStarted() { started.countDown(); }
          @Override public void onResult(String text) { fail("hung inference returned"); }
          @Override public void onError() { }
        };
        try (ParcelFileDescriptor asr = ParcelFileDescriptor.open(new File(directory, "en-es-it-pt.tzf.gz"), ParcelFileDescriptor.MODE_READ_ONLY);
             ParcelFileDescriptor vad = ParcelFileDescriptor.open(new File(directory, "silero_vad.onnx.gz"), ParcelFileDescriptor.MODE_READ_ONLY)) {
          IWorker worker = IWorker.Stub.asInterface(binder.get());
          worker.transcribe(audio, asr, vad, callback);
          assertTrue(started.await(30, TimeUnit.SECONDS));
          assertTrue("worker survived uncooperative inference", died.await(15, TimeUnit.SECONDS));
        }
      } finally { audio.close(); }
    } finally { context.unbindService(connection); }
  }

  public void testIsolatedWorkerPublicSample() throws Exception {
    Context context = getInstrumentation().getTargetContext();
    CountDownLatch connected = new CountDownLatch(1);
    AtomicReference<IWorker> worker = new AtomicReference<>();
    ServiceConnection connection = new ServiceConnection() {
      @Override public void onServiceConnected(ComponentName name, IBinder binder) { worker.set(IWorker.Stub.asInterface(binder)); connected.countDown(); }
      @Override public void onServiceDisconnected(ComponentName name) { }
    };
    assertTrue(context.bindService(new Intent(context, TranscriptionWorker.class), connection, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT));
    try {
      assertTrue(connected.await(30, TimeUnit.SECONDS));
      ByteBuffer input = map("speech.aac");
      SharedMemory audio = SharedMemory.create("speech", input.remaining());
      try {
        ByteBuffer writable = audio.mapReadWrite();
        writable.put(input);
        SharedMemory.unmap(writable);
        assertTrue(audio.setProtect(OsConstants.PROT_READ));
        File directory = context.getExternalFilesDir(null);
        CountDownLatch finished = new CountDownLatch(1);
        AtomicReference<String> result = new AtomicReference<>();
        IWorkerCallback callback = new IWorkerCallback.Stub() {
          @Override public void onStarted() { }
          @Override public void onResult(String text) { result.set(text); finished.countDown(); }
          @Override public void onError() { finished.countDown(); }
        };
        try (ParcelFileDescriptor asr = ParcelFileDescriptor.open(new File(directory, "en-es-it-pt.tzf.gz"), ParcelFileDescriptor.MODE_READ_ONLY);
             ParcelFileDescriptor vad = ParcelFileDescriptor.open(new File(directory, "silero_vad.onnx.gz"), ParcelFileDescriptor.MODE_READ_ONLY)) {
          worker.get().transcribe(audio, asr, vad, callback);
          assertTrue(finished.await(120, TimeUnit.SECONDS));
          assertNotNull(result.get());
          assertTrue(result.get().toLowerCase(java.util.Locale.ROOT).contains("country"));
        }
      } finally { audio.close(); }
    } finally { context.unbindService(connection); }
  }
}
