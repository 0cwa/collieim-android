package org.colliescribe.offline.ipc;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.os.Binder;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.colliescribe.offline.BuildConfig;
import org.colliescribe.ipc.v1.ITranscriptionCallback;
import org.colliescribe.ipc.v1.ITranscriptionService;

/** Pinned-client broker for one transcription session at a time. */
public class TranscriptionService extends Service {
  private final Object sessionLock = new Object();
  private long nextGeneration;
  private static final class Handshake {
    final int uid;
    final long challenge;
    final long generation;
    final IBinder.DeathRecipient death;
    final LinkedHashMap<Long, Boolean> confirmedCompletions = new LinkedHashMap<>();
    long highestAcceptedId;
    boolean confirmed;
    Handshake(int uid, long challenge, long generation, IBinder.DeathRecipient death) { this.uid = uid; this.challenge = challenge; this.generation = generation; this.death = death; }
  }
  private final Map<IBinder, Handshake> handshakes = new HashMap<>();
  private final Map<IBinder, Map<Long, TranscriptionSession>> publishing = new HashMap<>();
  private IBinder activeCallback;
  private TranscriptionSession active;
  void authenticate() {
    if (Build.VERSION.SDK_INT < 28 || BuildConfig.CLIENT_SIGNER_SHA256.isEmpty()) throw new SecurityException("No trusted clients configured");
    int uid = Binder.getCallingUid();
    String[] packages = getPackageManager().getPackagesForUid(uid);
    if (packages == null || packages.length != 1 || !(packages[0].equals("im.collie.app") || packages[0].equals("im.collie.app.trailblazer"))) throw new SecurityException("Untrusted UID");
    try {
      PackageInfo info = getPackageManager().getPackageInfo(packages[0], PackageManager.GET_SIGNING_CERTIFICATES);
      if (info.applicationInfo == null || info.applicationInfo.uid != uid || info.signingInfo == null || info.signingInfo.hasMultipleSigners()) throw new SecurityException("Untrusted signer");
      Signature[] signatures = info.signingInfo.getApkContentsSigners();
      if (signatures == null || signatures.length != 1) throw new SecurityException("Untrusted signer");
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(signatures[0].toByteArray());
      StringBuilder hex = new StringBuilder(64);
      for (byte b : digest) hex.append(String.format(Locale.ROOT, "%02x", b & 0xff));
      if (!hex.toString().equals(BuildConfig.CLIENT_SIGNER_SHA256)) throw new SecurityException("Untrusted signer");
    } catch (PackageManager.NameNotFoundException | java.security.NoSuchAlgorithmException e) {
      throw new SecurityException("Cannot verify caller", e);
    }
  }
  /** Package-private seam for deterministic lifecycle tests. */
  void beforeSessionRelease() { }
  private final ITranscriptionService.Stub binder = new ITranscriptionService.Stub() {
    @Override public long handshake(long challenge, ITranscriptionCallback callback) throws RemoteException {
      authenticate();
      if (callback == null) throw new IllegalArgumentException("Missing callback");
      IBinder token = callback.asBinder();
      int uid = Binder.getCallingUid();
      Handshake[] holder = new Handshake[1];
      synchronized (sessionLock) {
        if (handshakes.containsKey(token) || handshakes.size() >= 4 || nextGeneration == Long.MAX_VALUE) throw new SecurityException("Handshake unavailable");
        IBinder.DeathRecipient death = () -> dropHandshake(token, holder[0]);
        holder[0] = new Handshake(uid, challenge, ++nextGeneration, death);
        token.linkToDeath(death, 0);
        handshakes.put(token, holder[0]);
      }
      try { callback.onReady(challenge); } catch (RemoteException e) { dropHandshake(token, holder[0]); throw e; }
      return holder[0].generation;
    }
    @Override public void confirmHandshake(long challenge, long generation, ITranscriptionCallback callback) {
      authenticate();
      if (callback == null) throw new SecurityException("Missing callback");
      synchronized (sessionLock) {
        Handshake handshake = handshakes.get(callback.asBinder());
        if (handshake == null || handshake.uid != Binder.getCallingUid() || handshake.challenge != challenge || handshake.generation != generation) throw new SecurityException("No matching handshake");
        handshake.confirmed = true;
      }
    }
    @Override public void closeHandshake(long generation, ITranscriptionCallback callback) {
      authenticate();
      if (callback == null) return;
      Handshake handshake;
      synchronized (sessionLock) {
        handshake = handshakes.get(callback.asBinder());
        if (handshake == null || handshake.uid != Binder.getCallingUid() || handshake.generation != generation) return;
      }
      dropHandshake(callback.asBinder(), handshake);
    }
    @Override public long transcribe(long generation, long id, ParcelFileDescriptor audio, String mime, ITranscriptionCallback callback) {
      boolean accepted = false;
      try {
        authenticate();
        if (audio == null || callback == null || !"audio/aac".equals(mime)) return 0;
        int uid = Binder.getCallingUid();
        TranscriptionSession session;
        synchronized (sessionLock) {
          Handshake handshake = handshakes.get(callback.asBinder());
          if (handshake == null || !handshake.confirmed || handshake.uid != uid || handshake.generation != generation || active != null) return 0;
          if (id <= handshake.highestAcceptedId) return 0;
          int pendingCount = 0;
          for (Map<Long, TranscriptionSession> entries : publishing.values()) pendingCount += entries.size();
          if (pendingCount >= 4) return 0;
          Map<Long, TranscriptionSession> previous = publishing.get(callback.asBinder());
          if (previous != null && previous.containsKey(id)) return 0;
          AtomicReference<TranscriptionSession> reference = new AtomicReference<>();
          session = new TranscriptionSession(TranscriptionService.this, generation, id, uid, audio, callback, () -> {
            beforeSessionRelease();
            synchronized (sessionLock) {
              if (active == reference.get()) { active = null; activeCallback = null; }
              publishing.computeIfAbsent(callback.asBinder(), ignored -> new HashMap<>()).put(id, reference.get());
            }
          }, () -> {
            synchronized (sessionLock) {
              Map<Long, TranscriptionSession> entries = publishing.get(callback.asBinder());
              if (entries != null && entries.get(id) == reference.get()) {
                entries.remove(id);
                if (entries.isEmpty()) publishing.remove(callback.asBinder());
              }
              if (handshakes.get(callback.asBinder()) == handshake && reference.get().teardownConfirmed()) {
                handshake.confirmedCompletions.put(id, true);
                if (handshake.confirmedCompletions.size() > 32) {
                  handshake.confirmedCompletions.remove(handshake.confirmedCompletions.keySet().iterator().next());
                }
              }
            }
          });
          reference.set(session);
          active = session;
          activeCallback = callback.asBinder();
          handshake.highestAcceptedId = id;
          accepted = true;
        }
        session.start();
        return session.id;
      } finally {
        if (!accepted && audio != null) try { audio.close(); } catch (java.io.IOException ignored) { }
      }
    }
    @Override public void cancel(long generation, long id, ITranscriptionCallback callback) {
      authenticate();
      if (callback == null) throw new SecurityException("Missing callback");
      TranscriptionSession session;
      boolean completed;
      synchronized (sessionLock) {
        Handshake handshake = handshakes.get(callback.asBinder());
        if (handshake == null || !handshake.confirmed || handshake.uid != Binder.getCallingUid() || handshake.generation != generation) throw new SecurityException("No matching handshake");
        session = active != null && callback.asBinder().equals(activeCallback) && active.uid == Binder.getCallingUid() && active.generation == generation && active.id == id ? active : null;
        if (session == null) {
          Map<Long, TranscriptionSession> entries = publishing.get(callback.asBinder());
          if (entries != null) session = entries.get(id);
          if (session != null && session.generation != generation) session = null;
        }
        completed = session == null && handshake.confirmedCompletions.containsKey(id);
      }
      // An absent session cannot prove that its worker died. This includes a
      // fenced connection which timed out and already published an error.
      if (completed) return;
      if (session == null) throw new IllegalStateException("Session teardown is not confirmed");
      session.cancel();
    }
  };
  private void dropHandshake(IBinder token, Handshake expected) {
    Handshake handshake;
    TranscriptionSession session;
    synchronized (sessionLock) {
      if (handshakes.get(token) != expected) return;
      handshake = handshakes.remove(token);
      session = token.equals(activeCallback) && active != null && active.generation == expected.generation ? active : null;
    }
    if (handshake != null) try { token.unlinkToDeath(handshake.death, 0); } catch (java.util.NoSuchElementException ignored) { }
    if (session != null) session.cancel();
  }
  @Override public IBinder onBind(Intent intent) { return binder; }
  @Override public void onDestroy() {
    TranscriptionSession session;
    Map<IBinder, Handshake> remaining;
    synchronized (sessionLock) { session = active; active = null; activeCallback = null; remaining = new HashMap<>(handshakes); handshakes.clear(); }
    for (Map.Entry<IBinder, Handshake> entry : remaining.entrySet()) {
      try { entry.getKey().unlinkToDeath(entry.getValue().death, 0); } catch (java.util.NoSuchElementException ignored) { }
    }
    if (session != null) new Thread(session::requestCancel, "scribe-destroy").start();
    super.onDestroy();
  }
}
