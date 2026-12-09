package org.thoughtcrime.securesms.logsubmit;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;

import org.signal.core.util.Stopwatch;
import org.signal.core.util.logging.Log;
import org.signal.debuglogsviewer.DebugLogsViewer;
import org.signal.remoteconfig.RemoteConfig;
import org.thoughtcrime.securesms.database.LogDatabase;
import org.thoughtcrime.securesms.dependencies.AppDependencies;
import org.thoughtcrime.securesms.service.KeyCachingService;
import org.thoughtcrime.securesms.util.SingleLiveEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import io.reactivex.rxjava3.core.Observable;
import io.reactivex.rxjava3.core.ObservableEmitter;
import io.reactivex.rxjava3.schedulers.Schedulers;

public class SubmitDebugLogViewModel extends ViewModel {

  private static final String TAG = Log.tag(SubmitDebugLogViewModel.class);

  private static final int  CHUNK_SIZE                     = 10_000;
  private static final long SLOW_PREFIX_THRESHOLD_MILLIS   = 3_000L;

  private final SubmitDebugLogRepository    repo;
  private final MutableLiveData<Mode>       mode;
  private final SingleLiveEvent<Event>      event;
  private final SingleLiveEvent<Long>       slowPrefixWarning;
  private final long                        firstViewTime;
  private final byte[]                      trace;
  private final BooleanSupplier             isLockedSupplier;
  private final BooleanSupplier             showSlowDebugLogWarningSupplier;
  private final Supplier<LogDatabase>       logDatabaseSupplier;
  private final Runnable                    flushLogs;
  private final LongSupplier                clock;

  private SubmitDebugLogViewModel() {
    this(new SubmitDebugLogRepository(),
         KeyCachingService::isLocked,
         RemoteConfig::showSlowDebugLogWarning,
         () -> LogDatabase.getInstance(AppDependencies.getApplication()),
         Log::blockUntilAllWritesFinished,
         System::currentTimeMillis);
  }

  @VisibleForTesting
  SubmitDebugLogViewModel(@NonNull SubmitDebugLogRepository repo,
                          @NonNull BooleanSupplier isLockedSupplier,
                          @NonNull BooleanSupplier showSlowDebugLogWarningSupplier,
                          @NonNull Supplier<LogDatabase> logDatabaseSupplier,
                          @NonNull Runnable flushLogs,
                          @NonNull LongSupplier clock)
  {
    this.repo                            = repo;
    this.mode                            = new MutableLiveData<>();
    this.trace                           = new byte[0];
    this.firstViewTime                   = clock.getAsLong();
    this.event                           = new SingleLiveEvent<>();
    this.slowPrefixWarning               = new SingleLiveEvent<>();
    this.isLockedSupplier                = isLockedSupplier;
    this.showSlowDebugLogWarningSupplier = showSlowDebugLogWarningSupplier;
    this.logDatabaseSupplier             = logDatabaseSupplier;
    this.flushLogs                       = flushLogs;
    this.clock                           = clock;
  }

  @NonNull Observable<List<String>> getLogLinesObservable() {
    return Observable.<List<String>>create(emitter -> {
      Stopwatch stopwatch = new Stopwatch("log-loading");
      try {
        mode.postValue(Mode.LOADING);

        long prefixStartTime = clock.getAsLong();
        repo.getPrefixLogLines(prefixLines -> {
          try {
            long prefixDurationMillis = clock.getAsLong() - prefixStartTime;
            if (prefixDurationMillis > SLOW_PREFIX_THRESHOLD_MILLIS && shouldShowSlowPrefixWarning()) {
              slowPrefixWarning.postValue(prefixDurationMillis);
            }

            List<String> prefixStrings = new ArrayList<>();
            for (LogLine line : prefixLines) {
              prefixStrings.add(line.getText());
            }
            if (!emitter.isDisposed()) {
              emitter.onNext(new ArrayList<>(prefixStrings));
            }
            stopwatch.split("prefix");

            if (isLockedSupplier.getAsBoolean()) {
              completeWithPrefixOnly(emitter);
              return;
            }

            flushLogs.run();
            stopwatch.split("flush");

            LogDatabase logDatabase = logDatabaseSupplier.get();
            logDatabase.logs().trimToSize();
            stopwatch.split("trim-old");

            List<String> currentChunk = new ArrayList<>();
            logDatabase.getReadableDatabase().beginTransactionNonExclusive();
            try {
              try (LogDatabase.LogTable.CursorReader logReader = (LogDatabase.LogTable.CursorReader) logDatabase.logs().getAllBeforeTime(firstViewTime)) {
                stopwatch.split("initial-query");

                int count = 0;
                while (logReader.hasNext() && !emitter.isDisposed()) {
                  String next = logReader.next();
                  currentChunk.add(next);
                  count++;

                  if (count >= CHUNK_SIZE) {
                    emitter.onNext(currentChunk);
                    count = 0;
                    currentChunk = new ArrayList<>();
                  }
                }

                // Send final chunk if any remaining
                if (!emitter.isDisposed() && count > 0) {
                  emitter.onNext(currentChunk);
                }

                if (!emitter.isDisposed()) {
                  mode.postValue(Mode.NORMAL);
                  emitter.onComplete();
                }

                stopwatch.split("lines");
                stopwatch.stop(TAG);
              }
              logDatabase.getReadableDatabase().setTransactionSuccessful();
            } finally {
              logDatabase.getReadableDatabase().endTransaction();
            }
          } catch (Exception e) {
            if (isLockedSupplier.getAsBoolean()) {
              Log.w(TAG, "Unable to read persisted logs while locked; showing prefix logs only.", e);
              completeWithPrefixOnly(emitter);
            } else if (!emitter.isDisposed()) {
              Log.e(TAG, "Error loading log lines", e);
              emitter.onError(e);
            }
          } catch (AssertionError e) {
            if (isLockedSupplier.getAsBoolean()) {
              Log.w(TAG, "Keystore or log database unavailable while locked; showing prefix logs only.", e);
              completeWithPrefixOnly(emitter);
            } else {
              throw e;
            }
          }
        });
      } catch (Exception e) {
        if (!emitter.isDisposed()) {
          Log.e(TAG, "Error creating log lines observable", e);
          emitter.onError(e);
        }
      }
    }).subscribeOn(Schedulers.io());
  }

  private boolean shouldShowSlowPrefixWarning() {
    if (isLockedSupplier.getAsBoolean()) {
      return false;
    }
    try {
      return showSlowDebugLogWarningSupplier.getAsBoolean();
    } catch (RuntimeException e) {
      Log.w(TAG, "Unable to read slow debug log warning flag.", e);
      return false;
    }
  }

  private void completeWithPrefixOnly(@NonNull ObservableEmitter<List<String>> emitter) {
    if (!emitter.isDisposed()) {
      mode.postValue(Mode.NORMAL);
      emitter.onComplete();
    }
  }

  @NonNull LiveData<Mode> getMode() {
    return mode;
  }

  @NonNull LiveData<Optional<String>> onSubmitClicked(DebugLogsViewer.LogReader logReader) {
    mode.postValue(Mode.SUBMITTING);

    MutableLiveData<Optional<String>> result = new MutableLiveData<>();

    repo.submitLogFromReader(logReader, trace, value -> {
      mode.postValue(Mode.NORMAL);
      result.postValue(value);
    });

    return result;
  }

  @NonNull LiveData<Event> getEvents() {
    return event;
  }

  @NonNull LiveData<Long> getSlowPrefixWarning() {
    return slowPrefixWarning;
  }

  void onDiskSaveLocationReady(@Nullable Uri uri) {
    if (uri == null) {
      Log.w(TAG, "Null URI!");
      event.postValue(Event.FILE_SAVE_ERROR);
      return;
    }

    repo.writeLogToDisk(uri, firstViewTime, success -> {
      if (success) {
        event.postValue(Event.FILE_SAVE_SUCCESS);
      } else {
        event.postValue(Event.FILE_SAVE_ERROR);
      }
    });
  }

  enum Mode {
    NORMAL, LOADING, SUBMITTING
  }

  enum Event {
    FILE_SAVE_SUCCESS, FILE_SAVE_ERROR
  }

  public static class Factory extends ViewModelProvider.NewInstanceFactory {
    @Override
    public @NonNull<T extends ViewModel> T create(@NonNull Class<T> modelClass) {
      //noinspection ConstantConditions
      return modelClass.cast(new SubmitDebugLogViewModel());
    }
  }
}