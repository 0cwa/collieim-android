package org.thoughtcrime.securesms.logsubmit;

import android.app.Application;
import android.content.Context;
import android.net.Uri;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import org.signal.core.util.concurrent.SignalExecutors;
import org.signal.core.util.logging.Log;
import org.signal.core.util.logging.Scrubber;
import org.signal.remoteconfig.RemoteConfig;
import org.thoughtcrime.securesms.database.LogDatabase;
import org.thoughtcrime.securesms.dependencies.AppDependencies;
import org.thoughtcrime.securesms.service.KeyCachingService;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;


/**
 * Handles retrieving, scrubbing, and exporting debug logs.
 *
 * Adding a new log section:
 * - Create a new {@link LogSection}.
 * - Add it to {@link #SECTIONS}. The order of the list is the order the sections are displayed.
 */
public class SubmitDebugLogRepository {

  private static final String TAG = Log.tag(SubmitDebugLogRepository.class);

  private static final char   TITLE_DECORATION = '=';
  private static final int    MIN_DECORATIONS  = 5;
  private static final int    SECTION_SPACING  = 3;

  /** Ordered list of log sections. */
  private static final List<LogSection> SECTIONS = new ArrayList<LogSection>() {{
    add(new LogSectionSystemInfo());
    add(new LogSectionJobs());
    add(new LogSectionConstraints());
    add(new LogSectionCapabilities());
    add(new LogSectionMemory());
    add(new LogSectionLocalMetrics());
    add(new LogSectionRemoteConfig());
    add(new LogSectionPin());
    if (Build.VERSION.SDK_INT >= 28) {
      add(new LogSectionPower());
    }
    if (Build.VERSION.SDK_INT >= 30) {
      add(new LogSectionProcessExits());
    }
    add(new LogSectionBattery());
    add(new LogSectionNotifications());
    add(new LogSectionNotificationProfiles());
    add(new LogSectionExoPlayerPool());
    add(new LogSectionKeyPreferences());
    add(new LogSectionStories());
    add(new LogSectionChatFolders());
    add(new LogSectionRemoteBackups());
    add(new LogSectionPermissions());
    add(new LogSectionThreads());
    add(new LogSectionSuspiciousThreadDump());
    add(new LogSectionCurrentThreadDump());
    if (RemoteConfig.internalUser()) {
      add(new LogSectionSenderKey());
    }
    add(new LogSectionDatabaseSchema());
    add(new LogSectionRemappedRecords());
    add(new LogSectionDatabaseIssues());
    add(new LogSectionLogcat());
    add(new LogSectionLoggerHeader());
    // MOLLY: For new sections, override getContentLocked() if content must be visible while locked.
  }};

  private final Application     context;
  private final ExecutorService executor;

  public SubmitDebugLogRepository() {
    this.context  = AppDependencies.getApplication();
    this.executor = SignalExecutors.SERIAL;
  }

  public void getPrefixLogLines(@NonNull Consumer<List<LogLine>> callback) {
    executor.execute(() -> callback.accept(getPrefixLogLinesInternal()));
  }

  public void writeLogToDisk(@NonNull Uri uri, long untilTime, Consumer<Boolean> callback) {
    SignalExecutors.UNBOUNDED.execute(() -> {
      try (ZipOutputStream outputStream = new ZipOutputStream(context.getContentResolver().openOutputStream(uri))) {
        StringBuilder prefixLines = linesToStringBuilder(getPrefixLogLinesInternal(), null);

        outputStream.putNextEntry(new ZipEntry("log.txt"));
        outputStream.write(prefixLines.toString().getBytes(StandardCharsets.UTF_8));

        try (LogDatabase.LogTable.Reader reader = LogDatabase.getInstance(context).logs().getAllBeforeTime(untilTime)) {
          while (reader.hasNext()) {
            outputStream.write(Scrubber.scrub(reader.next()).toString().getBytes(StandardCharsets.UTF_8));
            outputStream.write("\n".getBytes());
          }
        } catch (IllegalStateException e) {
          if (!KeyCachingService.isLocked()) {
            Log.e(TAG, "Failed to read row!", e);
            throw new IOException("Failed to read log", e);
          }
        }

        outputStream.closeEntry();

        outputStream.putNextEntry(new ZipEntry("signal.trace"));
        outputStream.closeEntry();

      } catch (IOException | RuntimeException e) {
        Log.w(TAG, "Failed to save debug log", e);
        callback.accept(false);
        return;
      }
      callback.accept(true);
    });
  }

  @WorkerThread
  private @NonNull List<LogLine> getPrefixLogLinesInternal() {
    long startTime = System.currentTimeMillis();

    int maxTitleLength = SECTIONS.stream().reduce(0, (max, section) -> Math.max(max, section.getTitle().length()), Integer::sum);

    List<Future<List<LogLine>>> futures = new ArrayList<>(SECTIONS.size());
    for (LogSection section : SECTIONS) {
      futures.add(SignalExecutors.BOUNDED.submit(() -> getLinesForSection(context, section, maxTitleLength)));
    }

    List<LogLine> allLines = new ArrayList<>();
    for (int i = 0; i < futures.size(); i++) {
      List<LogLine> lines;
      try {
        lines = futures.get(i).get();
      } catch (InterruptedException | ExecutionException e) {
        Log.w(TAG, "Failed to read section " + SECTIONS.get(i).getTitle(), e);
        lines = new ArrayList<>();
      }

      allLines.addAll(lines);

      if (i != futures.size() - 1) {
        for (int j = 0; j < SECTION_SPACING; j++) {
          allLines.add(SimpleLogLine.EMPTY);
        }
      }
    }

    List<LogLine> withIds = new ArrayList<>(allLines.size());

    for (int i = 0; i < allLines.size(); i++) {
      withIds.add(new CompleteLogLine(i, allLines.get(i)));
    }

    Log.d(TAG, "Total time: " + (System.currentTimeMillis() - startTime) + " ms");

    return withIds;
  }

  @WorkerThread
  private static @NonNull List<LogLine> getLinesForSection(@NonNull Context context, @NonNull LogSection section, int maxTitleLength) {
    long startTime = System.currentTimeMillis();

    List<LogLine> out = new ArrayList<>();
    out.add(new SimpleLogLine(formatTitle(section.getTitle(), maxTitleLength), LogLine.Style.NONE, LogLine.Placeholder.NONE));

    if (section.hasContent()) {
      CharSequence content = Scrubber.scrub(LogSection.resolveContent(context, section, KeyCachingService.isLocked()));

      List<LogLine> lines = Stream.of(Pattern.compile("\\n").split(content))
                                  .map(s -> new SimpleLogLine(s, LogStyleParser.parseStyle(s), LogStyleParser.parsePlaceholderType(s)))
                                  .map(line -> (LogLine) line).collect(Collectors.toList());

      out.addAll(lines);
    }

    Log.d(TAG, "[" + section.getTitle() + "] Took " + (System.currentTimeMillis() - startTime) + " ms");

    return out;
  }

  private static @NonNull String formatTitle(@NonNull String title, int maxTitleLength) {
    int neededPadding = maxTitleLength - title.length();
    int leftPadding   = neededPadding  / 2;
    int rightPadding  = neededPadding  - leftPadding;

    StringBuilder out = new StringBuilder();

    for (int i = 0; i < leftPadding + MIN_DECORATIONS; i++) {
      out.append(TITLE_DECORATION);
    }

    out.append(' ').append(title).append(' ');

    for (int i = 0; i < rightPadding + MIN_DECORATIONS; i++) {
      out.append(TITLE_DECORATION);
    }

    return out.toString();
  }

  private static @NonNull StringBuilder linesToStringBuilder(@NonNull List<LogLine> lines, @Nullable String traceUrl) {
    StringBuilder stringBuilder = new StringBuilder();
    for (LogLine line : lines) {
      switch (line.getPlaceholderType()) {
        case NONE:
          stringBuilder.append(line.getText()).append('\n');
          break;
        case TRACE:
          stringBuilder.append(traceUrl).append('\n');
          break;
      }
    }

    return stringBuilder;
  }
}
