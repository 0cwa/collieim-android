package org.colliescribe.offline.ipc;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.os.SharedMemory;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.colliescribe.ipc.v1.ITranscriptionCallback;

/** A single terminal transition owns cleanup, then publishes exactly one terminal callback. */
final class TranscriptionSession {
  private final Context context;
  final long id;
  final long generation;
  final int uid;
  private final ITranscriptionCallback client;
  private final Runnable released;
  private final Runnable finished;
  private final AudioBuffer audio;
  private final Object lock = new Object();
  private final Object terminalLock = new Object();
  private final AtomicBoolean ended = new AtomicBoolean();
  final CountDownLatch terminationRequested = new CountDownLatch(1);
  private final AtomicReference<String> pendingText = new AtomicReference<>();
  private final CountDownLatch prepareDone = new CountDownLatch(1);
  private final CountDownLatch connectionResolved = new CountDownLatch(1);
  private final CountDownLatch connectionReady = new CountDownLatch(1);
  private final CountDownLatch workerDied = new CountDownLatch(1);
  private final CountDownLatch cleanupDone = new CountDownLatch(1);
  private volatile int workerUid = -1;
  private IWorker worker;
  private boolean bound;
  private boolean fenced;
  private boolean cancelled;
  private boolean teardownConfirmed;
  private SharedMemory memory;
  private ParcelFileDescriptor asr;
  private ParcelFileDescriptor vad;

  TranscriptionSession(Context context, long generation, long id, int uid, ParcelFileDescriptor source, ITranscriptionCallback client, Runnable released, Runnable finished) {
    this.context = context; this.generation = generation; this.id = id; this.uid = uid; this.client = client; this.released = released; this.finished = finished;
    this.audio = new AudioBuffer(source);
  }

  void start() { new Thread(this::prepare, "scribe-prepare").start(); }

  private void prepare() {
    boolean failed = false;
    try {
      ModelStore store = new ModelStore(context);
      ParcelFileDescriptor localAsr = store.openAsr();
      ParcelFileDescriptor localVad;
      try { localVad = store.openVad(); } catch (Exception e) { localAsr.close(); throw e; }
      SharedMemory localAudio;
      try { localAudio = audio.read(); } catch (Exception e) { localAsr.close(); localVad.close(); throw e; }
      synchronized (lock) {
        if (ended.get()) { localAsr.close(); localVad.close(); localAudio.close(); return; }
        asr = localAsr; vad = localVad; memory = localAudio;
      }
      boolean didBind = context.bindService(new Intent(context, TranscriptionWorker.class), connection, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT);
      synchronized (lock) { bound = didBind; }
      if (didBind) {
        new Thread(() -> {
          try {
            if (!connectionReady.await(10, TimeUnit.SECONDS)) {
              boolean expired;
              synchronized (lock) {
                expired = connectionReady.getCount() != 0;
                if (expired) fenced = true;
              }
              if (expired) complete(null, 1);
            }
          } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }, "scribe-bind-deadline").start();
      }
      if (!didBind) failed = true;
    } catch (Exception e) { failed = true; }
    finally { prepareDone.countDown(); }
    if (failed) complete(null, 1);
  }

  private final ServiceConnection connection = new ServiceConnection() {
    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
      IWorker current = IWorker.Stub.asInterface(binder);
      try {
        binder.linkToDeath(workerDied::countDown, 0);
        boolean reject;
        synchronized (lock) { worker = current; reject = fenced; }
        connectionResolved.countDown();
        if (reject) { try { current.cancel(); } catch (Exception ignored) { } return; }
        if (ended.get()) return;
        int actualUid = current.workerUid();
        int appId = actualUid % 100000;
        if (appId < 99000 || appId > 99999) throw new SecurityException("Not an isolated worker");
        synchronized (lock) {
          if (fenced) return;
          workerUid = actualUid;
          connectionReady.countDown();
        }
        SharedMemory localAudio;
        ParcelFileDescriptor localAsr;
        ParcelFileDescriptor localVad;
        synchronized (lock) { localAudio = memory; localAsr = asr; localVad = vad; }
        if (!ended.get()) current.transcribe(localAudio, localAsr, localVad, callback);
      } catch (Exception e) { connectionResolved.countDown(); complete(null, 1); }
    }
    @Override public void onServiceDisconnected(ComponentName name) { connectionReady.countDown(); connectionResolved.countDown(); complete(null, 1); }
    @Override public void onBindingDied(ComponentName name) { connectionReady.countDown(); connectionResolved.countDown(); complete(null, 1); }
    @Override public void onNullBinding(ComponentName name) { connectionReady.countDown(); connectionResolved.countDown(); complete(null, 1); }
  };

  private final IWorkerCallback callback = new IWorkerCallback.Stub() {
    @Override public void onStarted() { }
    @Override public void onResult(String text) {
      if (Binder.getCallingUid() != workerUid || text == null || text.length() > 256 * 1024) { complete(null, 1); return; }
      complete(text, 0);
    }
    @Override public void onError() { if (Binder.getCallingUid() == workerUid) complete(null, 1); }
  };

  private void complete(String text, int error) {
    synchronized (terminalLock) {
      if (!ended.compareAndSet(false, true)) return;
      terminationRequested.countDown();
      pendingText.set(text);
      new Thread(() -> cleanupAndPublish(error), "scribe-cleanup").start();
    }
  }

  void cancel() {
    requestCancel();
    try {
      if (!cleanupDone.await(20, TimeUnit.SECONDS) || !teardownConfirmed) throw new IllegalStateException("Worker teardown was not confirmed");
    } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("Interrupted while stopping worker", e); }
  }

  // Called by the cleanup thread after teardownConfirmed has been set.
  boolean teardownConfirmed() { return teardownConfirmed; }

  void requestCancel() {
    synchronized (terminalLock) {
      cancelled = true;
      pendingText.set(null);
      if (ended.compareAndSet(false, true)) {
        terminationRequested.countDown();
        new Thread(() -> cleanupAndPublish(2), "scribe-cleanup").start();
      }
    }
  }

  private void cleanupAndPublish(int error) {
    audio.close();
    try {
      prepareDone.await();
      boolean wasBound;
      synchronized (lock) { wasBound = bound; }
      if (wasBound) connectionResolved.await(2, TimeUnit.SECONDS);
      IWorker current;
      synchronized (lock) {
        current = worker;
        // A worker is recorded under this lock before any audio or model handoff.
        // Fence a connection that has not arrived before releasing its resources.
        if (wasBound && current == null) fenced = true;
      }
      if (wasBound && current == null) {
        // No handoff was possible; unbinding may leave an idle process alive.
        // Publish an error and release the slot, but never acknowledge its death.
        try { context.unbindService(connection); } catch (IllegalArgumentException ignored) { }
      }
      if (current != null) {
        try { current.cancel(); } catch (Exception ignored) { }
      }
      if (wasBound && current != null) try { context.unbindService(connection); } catch (IllegalArgumentException ignored) { }
      if (current != null) workerDied.await();
      synchronized (lock) {
        if (memory != null) { memory.close(); memory = null; }
        try { if (asr != null) asr.close(); } catch (IOException ignored) { }
        try { if (vad != null) vad.close(); } catch (IOException ignored) { }
        asr = null; vad = null; worker = null; bound = false;
      }
      synchronized (terminalLock) {
        teardownConfirmed = !wasBound || current != null;
        String text = pendingText.getAndSet(null);
        released.run();
        try {
          if (!teardownConfirmed) client.onError(generation, id, 3);
          else if (cancelled) client.onError(generation, id, 2);
          else if (text == null) client.onError(generation, id, error);
          else client.onResult(generation, id, text);
        } catch (RemoteException ignored) { }
        finally { finished.run(); cleanupDone.countDown(); }
      }
    } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
  }
}
