package org.thoughtcrime.securesms.database;

import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;

import org.signal.core.models.recipients.RecipientId;
import org.signal.core.util.concurrent.SignalExecutors;
import org.signal.core.util.logging.Log;
import org.signal.network.util.Preconditions;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.concurrent.Executor;

/** Resolves old recipient and thread IDs using the current database state. */
class RemappedRecords {
  private static final String TAG = Log.tag(RemappedRecords.class);
  private final Map<Object, Object> staleTrimJobs = new WeakHashMap<>();
  private final Object lifecycleLock = new Object();
  private boolean paused;
  private int running;
  private Object lifetime = new Object();
  private final Executor trimExecutor;
  private final Runnable trim;
  private final SignalDatabase owner;

  @VisibleForTesting
  RemappedRecords(Executor trimExecutor, Runnable trim) {
    this(null, trimExecutor, trim);
  }

  RemappedRecords(@NonNull SignalDatabase owner) {
    this(owner, SignalExecutors.BOUNDED, null);
  }

  @VisibleForTesting
  RemappedRecords(SignalDatabase owner, Executor trimExecutor, Runnable trim) {
    this.owner = owner;
    this.trimExecutor = trimExecutor;
    this.trim = trim;
  }

  static RemappedRecords getInstance() {
    return SignalDatabase.getInstance().getRemappedRecordsResolver();
  }

  @NonNull Optional<RecipientId> getRecipient(@NonNull RecipientId oldId) {
    Object lookupLifetime = currentLifetime();
    RecipientId result = database().getRemappedRecordTables().getRecipientMapping(oldId);
    scheduleStaleTrimIfNeeded(lookupLifetime, result != null);
    return Optional.ofNullable(result);
  }

  @NonNull Optional<Long> getThread(long oldId) {
    Object lookupLifetime = currentLifetime();
    Long result = database().getRemappedRecordTables().getThreadMapping(oldId);
    scheduleStaleTrimIfNeeded(lookupLifetime, result != null);
    return Optional.ofNullable(result);
  }

  void deleteThread(long oldId, long expectedNewId) {
    ensureInTransaction(database());
    database().getRemappedRecordTables().deleteThreadMapping(oldId, expectedNewId);
  }

  boolean areAnyRemapped(@NonNull Collection<RecipientId> recipientIds) {
    Object lookupLifetime = currentLifetime();
    boolean hasMapping = database().getRemappedRecordTables().hasRecipientMapping(recipientIds);
    scheduleStaleTrimIfNeeded(lookupLifetime, hasMapping);
    return hasMapping;
  }

  @NonNull String buildRemapDescription(@NonNull Collection<RecipientId> recipientIds) {
    Object lookupLifetime = currentLifetime();
    Map<RecipientId, RecipientId> snapshot = database().getRemappedRecordTables().getRecipientMappings(recipientIds);
    scheduleStaleTrimIfNeeded(lookupLifetime, !snapshot.isEmpty());
    StringBuilder builder = new StringBuilder();
    for (RecipientId original : recipientIds) {
      if (snapshot.containsKey(original)) {
        builder.append(original).append(" -> ").append(snapshot.get(original)).append(" ");
      }
    }
    return builder.toString();
  }

  /** Can only be called inside of a transaction. */
  void addRecipient(@NonNull RecipientId oldId, @NonNull RecipientId newId) {
    addRecipient(database(), oldId, newId);
  }

  void addRecipient(@NonNull SignalDatabase database, @NonNull RecipientId oldId, @NonNull RecipientId newId) {
    Log.w(TAG, "[Recipient] Remapping " + oldId + " to " + newId);
    Preconditions.checkArgument(!oldId.equals(newId), "Cannot remap an ID to the same thing!");
    ensureInTransaction(database);
    database.getRemappedRecordTables().addRecipientMapping(oldId, newId);
  }

  /** Can only be called inside of a transaction. */
  void addThread(long oldId, long newId) {
    addThread(database(), oldId, newId);
  }

  void addThread(@NonNull SignalDatabase database, long oldId, long newId) {
    Log.w(TAG, "[Thread] Remapping " + oldId + " to " + newId);
    Preconditions.checkArgument(oldId != newId, "Cannot remap an ID to the same thing!");
    ensureInTransaction(database);
    database.getRemappedRecordTables().addThreadMapping(oldId, newId);
  }

  private Object currentLifetime() {
    synchronized (lifecycleLock) { return paused ? null : lifetime; }
  }

  private void scheduleStaleTrimIfNeeded(Object lookupLifetime, boolean hasMappings) {
    if (!hasMappings) return;
    synchronized (lifecycleLock) {
      if (paused || lookupLifetime == null || lifetime != lookupLifetime) return;
      // A transactional read may roll back. Let a later committed lookup schedule cleanup.
      try {
        final SignalDatabase target = database();
        final SQLiteDatabase connection = target.getSignalWritableDatabase();
        if (connection.inTransaction()) return;
        scheduleTrim(connection.connectionIdentity(), () -> {
          if (trim != null) trim.run();
          else target.getRemappedRecordTables().trimStaleMappings(connection);
        });
      } catch (RuntimeException failure) {
        Log.w(TAG, "Unable to prepare remap cleanup; a later lookup may retry.", failure);
      }
    }
  }

  @VisibleForTesting
  void scheduleTrim(@NonNull Object generation, @NonNull Runnable action) {
    synchronized (lifecycleLock) {
      if (paused) return;
      final Object acceptedLifetime = lifetime;
      final Object job = new Object();
      synchronized (staleTrimJobs) {
        if (staleTrimJobs.containsKey(generation)) return;
        staleTrimJobs.put(generation, job);
      }
      try {
        trimExecutor.execute(() -> {
          synchronized (lifecycleLock) {
            if (paused || lifetime != acceptedLifetime) {
              forgetTrim(generation, job);
              return;
            }
            running++;
          }
          boolean completed = false;
          try {
            action.run();
            completed = true;
          } catch (RuntimeException failure) {
            Log.w(TAG, "Unable to trim stale remaps; a later lookup may retry.", failure);
          } finally {
            if (!completed) forgetTrim(generation, job);
            synchronized (lifecycleLock) {
              running--;
              lifecycleLock.notifyAll();
            }
          }
        });
      } catch (RuntimeException failure) {
        forgetTrim(generation, job);
        Log.w(TAG, "Unable to schedule remap cleanup; a later lookup may retry.", failure);
      } catch (Error failure) {
        forgetTrim(generation, job);
        throw failure;
      }
    }
  }

  /** Revoke queued cleanup and wait for accepted workers before the helper closes its handle. */
  void pauseAndDrain() {
    boolean interrupted = false;
    synchronized (lifecycleLock) {
      paused = true;
      lifetime = new Object();
      synchronized (staleTrimJobs) { staleTrimJobs.clear(); }
      while (running != 0) {
        try {
          lifecycleLock.wait();
        } catch (InterruptedException e) {
          interrupted = true;
        }
      }
    }
    if (interrupted) Thread.currentThread().interrupt();
  }

  void resumeAfterClose() {
    synchronized (lifecycleLock) { paused = false; }
  }

  private void forgetTrim(Object generation, Object job) {
    synchronized (staleTrimJobs) {
      if (staleTrimJobs.get(generation) == job) staleTrimJobs.remove(generation);
    }
  }

  private SignalDatabase database() {
    return owner != null ? owner : SignalDatabase.getInstance();
  }

  private void ensureInTransaction(@NonNull SignalDatabase database) {
    if (!database.getSignalWritableDatabase().inTransaction()) {
      throw new IllegalStateException("Must be in a transaction!");
    }
  }
}
