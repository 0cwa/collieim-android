package org.thoughtcrime.securesms.logsubmit

import android.app.Application
import android.os.Looper
import io.mockk.every
import io.mockk.mockk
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
import org.thoughtcrime.securesms.database.LogDatabase
import org.thoughtcrime.securesms.dependencies.AppRemoteConfigDependencies
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.service.KeyCachingService
import org.thoughtcrime.securesms.testutil.EmptyLogger
import java.security.KeyStoreException
import java.security.UnrecoverableKeyException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.function.Consumer

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, manifest = Config.NONE, sdk = [35])
class SubmitDebugLogViewModelTest {

  private var wasUnderTest = false

  @Before
  fun setUp() {
    wasUnderTest = RemoteConfig.underTest
    SignalStore.testInject(null)
    RemoteConfig.initDependencies(AppRemoteConfigDependencies)
    RemoteConfig.initialized = false
    RemoteConfig.underTest = true
    Log.initialize(EmptyLogger())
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
    val viewModel = SubmitDebugLogViewModel(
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

    val observer = viewModel.getLogLinesObservable().test()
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
    assertNull(viewModel.slowPrefixWarning.value)
    assertEquals(SubmitDebugLogViewModel.Mode.NORMAL, viewModel.mode.value)
  }

  @Test
  fun `mid-load lock transition emits prefix logs when LogDatabase throws keystore AssertionError`() {
    val locked = AtomicBoolean(false)
    val viewModel = SubmitDebugLogViewModel(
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

    val observer = viewModel.getLogLinesObservable().test()
    assertTrue(observer.await(5, TimeUnit.SECONDS))
    shadowOf(Looper.getMainLooper()).idle()

    observer.assertNoErrors()
    observer.assertComplete()
    assertEquals(
      listOf("===== SYSINFO =====", "===== LOGCAT =====", "unlock failure trace"),
      observer.values().single()
    )
    assertEquals(SubmitDebugLogViewModel.Mode.NORMAL, viewModel.mode.value)
  }

  @Test
  fun `mid-load lock transition emits prefix logs when LogDatabase throws KeyStore RuntimeException`() {
    val locked = AtomicBoolean(false)
    val viewModel = SubmitDebugLogViewModel(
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

    val observer = viewModel.getLogLinesObservable().test()
    assertTrue(observer.await(5, TimeUnit.SECONDS))
    shadowOf(Looper.getMainLooper()).idle()

    observer.assertNoErrors()
    observer.assertComplete()
    assertEquals(listOf("===== SYSINFO =====", "locked logcat line"), observer.values().single())
    assertEquals(SubmitDebugLogViewModel.Mode.NORMAL, viewModel.mode.value)
  }

  @Test
  fun `unlocked state propagates IllegalStateException from LogDatabase`() {
    val failure = IllegalStateException("Database in unexpected state")
    val viewModel = SubmitDebugLogViewModel(
      fakeRepository("===== SYSINFO ====="),
      { false },
      { false },
      { throw failure },
      { },
      { 1_000L }
    )

    val observer = viewModel.getLogLinesObservable().test()
    assertTrue(observer.await(5, TimeUnit.SECONDS))

    observer.assertError(failure)
  }

  @Test
  fun `unlocked state still propagates unexpected LogDatabase failure`() {
    val failure = RuntimeException("unexpected log database corruption")
    val viewModel = SubmitDebugLogViewModel(
      fakeRepository("===== SYSINFO ====="),
      { false },
      { false },
      { throw failure },
      { },
      { 1_000L }
    )

    val observer = viewModel.getLogLinesObservable().test()
    assertTrue(observer.await(5, TimeUnit.SECONDS))

    observer.assertError(failure)
  }

  @Test
  fun `unlocked state recovers safely if RemoteConfig throws during slow prefix check`() {
    val clockValue = AtomicLong(1_000L)
    val logDatabase = emptyLogDatabase()
    val viewModel = SubmitDebugLogViewModel(
      fakeRepository("===== SYSINFO =====", "prefix line"),
      { false },
      { throw IllegalStateException("RemoteConfig not initialized") },
      { logDatabase },
      { },
      { clockValue.getAndAdd(5_000L) }
    )

    val observer = viewModel.getLogLinesObservable().test()
    assertTrue(observer.await(5, TimeUnit.SECONDS))
    shadowOf(Looper.getMainLooper()).idle()

    observer.assertNoErrors()
    observer.assertComplete()
    assertEquals(listOf("===== SYSINFO =====", "prefix line"), observer.values().single())
    assertNull(viewModel.slowPrefixWarning.value)
    assertEquals(SubmitDebugLogViewModel.Mode.NORMAL, viewModel.mode.value)
  }
}
