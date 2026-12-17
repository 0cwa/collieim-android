/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.logsubmit

import android.app.Application
import android.net.Uri
import android.os.Looper
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.signal.core.util.logging.Log
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.database.LogDatabase
import org.thoughtcrime.securesms.dependencies.AppRemoteConfigDependencies
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.service.KeyCachingService
import org.thoughtcrime.securesms.testutil.LogRecorder
import java.security.KeyStoreException
import java.security.UnrecoverableKeyException
import java.util.Optional
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.function.Consumer

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class SubmitDebugLogViewModelTest {

  private var wasUnderTest = false
  private lateinit var repo: SubmitDebugLogRepository
  private lateinit var viewModel: SubmitDebugLogViewModel

  @Before
  fun setUp() {
    wasUnderTest = RemoteConfig.underTest
    SignalStore.testInject(null)
    RemoteConfig.initDependencies(AppRemoteConfigDependencies)
    RemoteConfig.initialized = false
    RemoteConfig.underTest = true
    Log.initialize(LogRecorder())
    repo = mockk(relaxed = true)
    viewModel = SubmitDebugLogViewModel(repo)
  }

  @After
  fun tearDown() {
    SignalStore.testInject(null)
    RemoteConfig.initialized = false
    RemoteConfig.underTest = wasUnderTest
  }

  private fun fakeRepository(vararg lines: String): SubmitDebugLogRepository {
    val repo = mockk<SubmitDebugLogRepository>()
    val logLines: List<LogLine> = lines.map { SimpleLogLine(it, LogLine.Style.NONE, LogLine.Placeholder.NONE) }
    every { repo.getPrefixLogLines(any()) } answers {
      firstArg<Consumer<List<LogLine>>>().accept(logLines)
    }
    return repo
  }

  private fun emptyLogDatabase(): LogDatabase {
    val logDatabase = mockk<LogDatabase>()
    val logTable = mockk<LogDatabase.LogTable>(relaxed = true)
    val readableDatabase = mockk<SQLiteDatabase>(relaxed = true)
    val cursorReader = mockk<LogDatabase.LogTable.CursorReader>(relaxed = true)

    every { cursorReader.hasNext() } returns false
    every { logTable.getAllBeforeTime(any()) } returns cursorReader
    every { logDatabase.logs } returns logTable
    every { logDatabase.readableDatabase } returns readableDatabase
    return logDatabase
  }

  @Test
  fun `locked state skips RemoteConfig and LogDatabase and emits prefix logs`() {
    assertTrue(KeyCachingService.isLocked())
    val remoteConfigCalled = AtomicBoolean(false)
    val logDatabaseCalled = AtomicBoolean(false)
    val flushLogsCalled = AtomicBoolean(false)
    val clockValue = AtomicLong(1_000L)
    val lockedViewModel = SubmitDebugLogViewModel(
      fakeRepository("===== SYSINFO =====", "===== LOGCAT =====", "unlock failure trace"),
      KeyCachingService::isLocked,
      {
        remoteConfigCalled.set(true)
        throw AssertionError("RemoteConfig.showSlowDebugLogWarning must not run while locked")
      },
      {
        logDatabaseCalled.set(true)
        throw AssertionError("LogDatabase must not be accessed while locked")
      },
      { flushLogsCalled.set(true) },
      { clockValue.getAndAdd(5_000L) }
    )

    val observer = lockedViewModel.getLogLinesObservable().test()
    assertTrue(observer.await(5, TimeUnit.SECONDS))
    shadowOf(Looper.getMainLooper()).idle()

    observer.assertNoErrors()
    observer.assertComplete()
    observer.assertValueCount(1)
    assertEquals(
      listOf("===== SYSINFO =====", "===== LOGCAT =====", "unlock failure trace"),
      observer.values().single()
    )
    assertFalse(remoteConfigCalled.get())
    assertFalse(logDatabaseCalled.get())
    assertFalse(flushLogsCalled.get())
    assertFalse(RemoteConfig.initialized)
    assertNull(lockedViewModel.slowPrefixWarning.value)
    assertEquals(SubmitDebugLogViewModel.Mode.NORMAL, lockedViewModel.mode.value)
  }

  @Test
  fun `mid-load lock transition emits prefix logs when LogDatabase throws keystore AssertionError`() {
    val locked = AtomicBoolean(false)
    val lockedViewModel = SubmitDebugLogViewModel(
      fakeRepository("===== SYSINFO =====", "===== LOGCAT =====", "unlock failure trace"),
      { locked.get() },
      { false },
      {
        locked.set(true)
        throw AssertionError(UnrecoverableKeyException("AndroidKeyStore key unavailable"))
      },
      { },
      { 1_000L }
    )

    val observer = lockedViewModel.getLogLinesObservable().test()
    assertTrue(observer.await(5, TimeUnit.SECONDS))
    shadowOf(Looper.getMainLooper()).idle()

    observer.assertNoErrors()
    observer.assertComplete()
    assertEquals(
      listOf("===== SYSINFO =====", "===== LOGCAT =====", "unlock failure trace"),
      observer.values().single()
    )
    assertEquals(SubmitDebugLogViewModel.Mode.NORMAL, lockedViewModel.mode.value)
  }

  @Test
  fun `mid-load lock transition emits prefix logs when LogDatabase throws KeyStore RuntimeException`() {
    val locked = AtomicBoolean(false)
    val lockedViewModel = SubmitDebugLogViewModel(
      fakeRepository("===== SYSINFO =====", "locked logcat line"),
      { locked.get() },
      { false },
      {
        locked.set(true)
        throw RuntimeException("KeyStore failure", KeyStoreException("keystore unavailable"))
      },
      { },
      { 1_000L }
    )

    val observer = lockedViewModel.getLogLinesObservable().test()
    assertTrue(observer.await(5, TimeUnit.SECONDS))
    shadowOf(Looper.getMainLooper()).idle()

    observer.assertNoErrors()
    observer.assertComplete()
    assertEquals(listOf("===== SYSINFO =====", "locked logcat line"), observer.values().single())
    assertEquals(SubmitDebugLogViewModel.Mode.NORMAL, lockedViewModel.mode.value)
  }

  @Test
  fun `unlocked state propagates IllegalStateException from LogDatabase`() {
    val failure = IllegalStateException("Database in unexpected state")
    val unlockedViewModel = SubmitDebugLogViewModel(
      fakeRepository("===== SYSINFO ====="),
      { false },
      { false },
      { throw failure },
      { },
      { 1_000L }
    )

    val observer = unlockedViewModel.getLogLinesObservable().test()
    assertTrue(observer.await(5, TimeUnit.SECONDS))

    observer.assertError(failure)
  }

  @Test
  fun `unlocked state still propagates unexpected LogDatabase failure`() {
    val failure = RuntimeException("unexpected log database corruption")
    val unlockedViewModel = SubmitDebugLogViewModel(
      fakeRepository("===== SYSINFO ====="),
      { false },
      { false },
      { throw failure },
      { },
      { 1_000L }
    )

    val observer = unlockedViewModel.getLogLinesObservable().test()
    assertTrue(observer.await(5, TimeUnit.SECONDS))

    observer.assertError(failure)
  }

  @Test
  fun `unlocked state recovers safely if RemoteConfig throws during slow prefix check`() {
    val clockValue = AtomicLong(1_000L)
    val logDatabase = emptyLogDatabase()
    val unlockedViewModel = SubmitDebugLogViewModel(
      fakeRepository("===== SYSINFO =====", "prefix line"),
      { false },
      { throw IllegalStateException("RemoteConfig not initialized") },
      { logDatabase },
      { },
      { clockValue.getAndAdd(5_000L) }
    )

    val observer = unlockedViewModel.getLogLinesObservable().test()
    assertTrue(observer.await(5, TimeUnit.SECONDS))
    shadowOf(Looper.getMainLooper()).idle()

    observer.assertNoErrors()
    observer.assertComplete()
    assertEquals(listOf("===== SYSINFO =====", "prefix line"), observer.values().single())
    assertNull(unlockedViewModel.slowPrefixWarning.value)
    assertEquals(SubmitDebugLogViewModel.Mode.NORMAL, unlockedViewModel.mode.value)
  }

  @Test
  fun `onDiskSaveLocationReady stores saved log and resets mode to NORMAL`() {
    val uri = Uri.parse("content://documents/collie-debug-log.txt")
    val saved = SavedDebugLog(uri, "collie-debug-log.txt", 2048L, "collie-debug-log.txt")

    every { repo.writeLogToDisk(eq(uri), any(), eq("collie-debug-log.txt"), any()) } answers {
      val callback = arg<Consumer<Optional<SavedDebugLog>>>(3)
      callback.accept(Optional.of(saved))
    }

    viewModel.onDiskSaveLocationReady(uri, "collie-debug-log.txt")
    shadowOf(Looper.getMainLooper()).idle()

    assertEquals(SubmitDebugLogViewModel.Mode.NORMAL, viewModel.mode.value)
    assertEquals(saved, viewModel.savedLog.value)
    assertNull(viewModel.errorMessageRes.value)
  }

  @Test
  fun `save failure clears exporting state and sets inline save error`() {
    val uri = Uri.parse("content://documents/collie-debug-log.txt")

    every { repo.writeLogToDisk(eq(uri), any(), any(), any()) } answers {
      val callback = arg<Consumer<Optional<SavedDebugLog>>>(3)
      callback.accept(Optional.empty())
    }

    viewModel.onDiskSaveLocationReady(uri, "fallback.txt")
    shadowOf(Looper.getMainLooper()).idle()

    assertEquals(SubmitDebugLogViewModel.Mode.NORMAL, viewModel.mode.value)
    assertNull(viewModel.savedLog.value)
    assertEquals(R.string.CollieDebugLog__error_save, viewModel.errorMessageRes.value)
  }

  @Test
  fun `null URI sets inline save error and NORMAL mode`() {
    viewModel.onDiskSaveLocationReady(null)
    shadowOf(Looper.getMainLooper()).idle()

    assertEquals(SubmitDebugLogViewModel.Mode.NORMAL, viewModel.mode.value)
    assertEquals(R.string.CollieDebugLog__error_save, viewModel.errorMessageRes.value)
  }

  @Test
  fun `single-flight guard prevents concurrent save and share operations`() {
    val uri = Uri.parse("content://documents/collie-debug-log.txt")
    var capturedCallback: Consumer<Optional<SavedDebugLog>>? = null

    every { repo.writeLogToDisk(eq(uri), any(), any(), any()) } answers {
      capturedCallback = arg(3)
    }

    viewModel.onDiskSaveLocationReady(uri, "first.txt")
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(SubmitDebugLogViewModel.Mode.EXPORTING, viewModel.mode.value)

    // Second save and share attempts while first export is still running must be ignored.
    viewModel.onDiskSaveLocationReady(uri, "second.txt")
    viewModel.onShareClicked()

    verify(exactly = 1) { repo.writeLogToDisk(any(), any(), any(), any()) }
    verify(exactly = 0) { repo.exportLogForSharing(any(), any()) }

    capturedCallback!!.accept(Optional.of(SavedDebugLog(uri, "first.txt", 100L, "first.txt")))
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(SubmitDebugLogViewModel.Mode.NORMAL, viewModel.mode.value)
  }

  @Test
  fun `onShareClicked reuses saved log when already saved without re-exporting`() {
    val uri = Uri.parse("content://documents/saved.txt")
    val saved = SavedDebugLog(uri, "saved.txt", 512L, "saved.txt")

    every { repo.writeLogToDisk(eq(uri), any(), any(), any()) } answers {
      arg<Consumer<Optional<SavedDebugLog>>>(3).accept(Optional.of(saved))
    }

    val emittedShares = mutableListOf<SavedDebugLog>()
    viewModel.shareLogEvent.observeForever { emittedShares.add(it) }

    viewModel.onDiskSaveLocationReady(uri, "saved.txt")
    shadowOf(Looper.getMainLooper()).idle()

    viewModel.onShareClicked()
    shadowOf(Looper.getMainLooper()).idle()

    verify(exactly = 0) { repo.exportLogForSharing(any(), any()) }
    assertEquals(listOf(saved), emittedShares)
  }

  @Test
  fun `onShareClicked exports locally when no saved log exists and surfaces share error on failure`() {
    every { repo.exportLogForSharing(any(), any()) } answers {
      arg<Consumer<Optional<SavedDebugLog>>>(1).accept(Optional.empty())
    }

    viewModel.onShareClicked()
    shadowOf(Looper.getMainLooper()).idle()

    assertEquals(SubmitDebugLogViewModel.Mode.NORMAL, viewModel.mode.value)
    assertEquals(R.string.CollieDebugLog__error_share, viewModel.errorMessageRes.value)
  }

  @Test
  fun `onShareFreshExportClicked bypasses existing savedLog and exports a fresh share copy`() {
    val safUri = Uri.parse("content://com.android.externalstorage.documents/document/saved.txt")
    val saved = SavedDebugLog(safUri, "saved.txt", 512L, "saved.txt")
    val freshUri = Uri.parse("content://im.collie.fileprovider/debug_logs/fresh.txt")
    val fresh = SavedDebugLog(freshUri, "fresh.txt", 512L, "fresh.txt")

    every { repo.writeLogToDisk(eq(safUri), any(), any(), any()) } answers {
      arg<Consumer<Optional<SavedDebugLog>>>(3).accept(Optional.of(saved))
    }
    every { repo.exportLogForSharing(any(), any()) } answers {
      arg<Consumer<Optional<SavedDebugLog>>>(1).accept(Optional.of(fresh))
    }

    val emittedShares = mutableListOf<SavedDebugLog>()
    viewModel.shareLogEvent.observeForever { emittedShares.add(it) }

    viewModel.onDiskSaveLocationReady(safUri, "saved.txt")
    shadowOf(Looper.getMainLooper()).idle()

    viewModel.onShareFreshExportClicked()
    shadowOf(Looper.getMainLooper()).idle()

    verify(exactly = 1) { repo.exportLogForSharing(any(), any()) }
    assertEquals(listOf(fresh), emittedShares)
  }

  @Test
  fun `getLogLinesObservable does not clobber EXPORTING mode while an export is in flight`() {
    val uri = Uri.parse("content://documents/collie-debug-log.txt")
    var capturedCallback: Consumer<Optional<SavedDebugLog>>? = null

    every { repo.writeLogToDisk(eq(uri), any(), any(), any()) } answers {
      capturedCallback = arg(3)
    }
    every { repo.getPrefixLogLines(any()) } answers {
      arg<Consumer<List<LogLine>>>(0).accept(
        listOf(SimpleLogLine("===== SYSINFO =====", LogLine.Style.NONE, LogLine.Placeholder.NONE))
      )
    }

    val observedModes = mutableListOf<SubmitDebugLogViewModel.Mode>()
    viewModel.mode.observeForever { observedModes.add(it) }

    viewModel.onDiskSaveLocationReady(uri, "inflight.txt")
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(SubmitDebugLogViewModel.Mode.EXPORTING, viewModel.mode.value)

    // Simulate Activity recreation re-subscribing to log lines while export is still running.
    val observer = viewModel.logLinesObservable.test()
    observer.awaitDone(5, TimeUnit.SECONDS)
    shadowOf(Looper.getMainLooper()).idle()

    assertEquals(SubmitDebugLogViewModel.Mode.EXPORTING, viewModel.mode.value)
    assertEquals(listOf(SubmitDebugLogViewModel.Mode.EXPORTING), observedModes)

    capturedCallback!!.accept(Optional.of(SavedDebugLog(uri, "inflight.txt", 128L, "inflight.txt")))
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(SubmitDebugLogViewModel.Mode.NORMAL, viewModel.mode.value)
  }
}
