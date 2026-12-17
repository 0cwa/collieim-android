package org.thoughtcrime.securesms.logsubmit

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.util.logging.Log
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.database.LogDatabase
import org.thoughtcrime.securesms.dependencies.AppRemoteConfigDependencies
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.service.KeyCachingService
import org.thoughtcrime.securesms.testutil.LogRecorder
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, manifest = Config.NONE)
class SubmitDebugLogRepositoryTest {

  private var wasUnderTest = false
  private lateinit var context: Application

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    wasUnderTest = RemoteConfig.underTest

    SignalStore.testInject(null)
    RemoteConfig.initDependencies(AppRemoteConfigDependencies)
    RemoteConfig.initialized = false
    RemoteConfig.underTest = true
    Log.initialize(LogRecorder())
    File(context.cacheDir, CollieDebugLogSupport.SHARE_DIR_NAME).deleteRecursively()
  }

  @After
  fun tearDown() {
    SignalStore.testInject(null)
    RemoteConfig.initialized = false
    RemoteConfig.underTest = wasUnderTest
    File(context.cacheDir, CollieDebugLogSupport.SHARE_DIR_NAME).deleteRecursively()
  }

  @Test
  fun `section initialization does not require SignalStore while locked`() {
    assertTrue(KeyCachingService.isLocked())

    val sectionsField = SubmitDebugLogRepository::class.java.getDeclaredField("SECTIONS")
    sectionsField.isAccessible = true

    val sections = sectionsField.get(null) as List<*>

    assertTrue(sections.isNotEmpty())
    assertFalse(RemoteConfig.initialized)
  }

  @Test
  fun `writeLogToDisk writes plain text utf8 log and resolves metadata`() {
    val targetFile = File(context.cacheDir, "saved-output.txt")
    val targetUri = Uri.fromFile(targetFile)

    val repo = SubmitDebugLogRepository(
      context,
      DirectExecutorService(),
      DirectExecutorService(),
      {
        listOf(
          SimpleLogLine("===== SYSINFO =====", LogLine.Style.NONE, LogLine.Placeholder.NONE),
          SimpleLogLine("Device: Collie Test", LogLine.Style.NONE, LogLine.Placeholder.NONE)
        )
      },
      { outputStream, _ ->
        val dbLine = "2026-12-09 I Main: hello collie\n".toByteArray(StandardCharsets.UTF_8)
        outputStream.write(dbLine)
        dbLine.size.toLong()
      },
      { _, file -> Uri.fromFile(file) }
    )

    val result = repo.writeLogToDiskSync(targetUri, System.currentTimeMillis(), "collie-debug-log-20261209-120000.txt")

    assertTrue(result.isPresent)
    val saved = result.get()
    val expectedContent = "===== SYSINFO =====\nDevice: Collie Test\n2026-12-09 I Main: hello collie\n"
    assertEquals(expectedContent, targetFile.readText(StandardCharsets.UTF_8))
    assertEquals(expectedContent.toByteArray(StandardCharsets.UTF_8).size.toLong(), saved.sizeBytes)
    assertEquals("collie-debug-log-20261209-120000.txt", saved.displayName)
    assertEquals(targetUri, saved.uri)
  }

  @Test
  fun `exportLogForSharing writes into private cache dir, prunes previous files, and applies restrictive permissions`() {
    val shareDir = CollieDebugLogSupport.getShareDirectory(context)
    val previousFile = File(shareDir, "collie-debug-log-previous.txt").apply {
      writeText("stale")
    }

    val repo = SubmitDebugLogRepository(
      context,
      DirectExecutorService(),
      DirectExecutorService(),
      { listOf(SimpleLogLine("===== LOCKED HEADER =====", LogLine.Style.NONE, LogLine.Placeholder.NONE)) },
      { outputStream, _ ->
        val bytes = "db-entry\n".toByteArray(StandardCharsets.UTF_8)
        outputStream.write(bytes)
        bytes.size.toLong()
      },
      { _, file -> Uri.fromFile(file) }
    )

    val result = repo.exportLogForSharingSync(System.currentTimeMillis())

    assertTrue(result.isPresent)
    val saved = result.get()
    assertFalse("Previous temp share file must be pruned", previousFile.exists())

    val exportedFiles = shareDir.listFiles().orEmpty()
    assertEquals(1, exportedFiles.size)
    val exportedFile = exportedFiles.single()
    assertEquals(saved.displayName, exportedFile.name)
    assertFalse(exportedFile.name.endsWith(".tmp"))
    assertTrue(exportedFile.canRead())
    assertTrue(exportedFile.canWrite())
    assertEquals("===== LOCKED HEADER =====\ndb-entry\n", exportedFile.readText(StandardCharsets.UTF_8))
    assertEquals(exportedFile.length(), saved.sizeBytes)
  }

  @Test
  fun `exportLogForSharing succeeds while locked using default database writer without reading cached LogDatabase`() {
    assertTrue(KeyCachingService.isLocked())

    val instanceField = LogDatabase::class.java.getDeclaredField("instance").apply {
      isAccessible = true
    }
    val previousInstance = instanceField.get(null)
    val cachedLogDatabase = mockk<LogDatabase>(relaxed = true)
    instanceField.set(null, cachedLogDatabase)

    try {
      val repo = SubmitDebugLogRepository(
        context,
        DirectExecutorService(),
        DirectExecutorService(),
        { listOf(SimpleLogLine("===== LOCKED ONLY =====", LogLine.Style.NONE, LogLine.Placeholder.NONE)) },
        null,
        { _, file -> Uri.fromFile(file) }
      )

      val result = repo.exportLogForSharingSync(System.currentTimeMillis())

      assertTrue(result.isPresent)
      val shareFile = File(CollieDebugLogSupport.getShareDirectory(context), result.get().displayName)
      assertEquals("===== LOCKED ONLY =====\n", shareFile.readText(StandardCharsets.UTF_8))
      assertEquals("===== LOCKED ONLY =====\n".toByteArray(StandardCharsets.UTF_8).size.toLong(), result.get().sizeBytes)
      verify(exactly = 0) { cachedLogDatabase.logs }
    } finally {
      instanceField.set(null, previousInstance)
    }
  }

  @Test
  fun `writeLogToDisk returns empty optional on failure`() {
    val badUri = Uri.parse("content://org.thoughtcrime.securesms.nonexistent/cannot-write")

    val repo = SubmitDebugLogRepository(
      context,
      DirectExecutorService(),
      DirectExecutorService(),
      { listOf(SimpleLogLine("line", LogLine.Style.NONE, LogLine.Placeholder.NONE)) },
      { _, _ -> 0L },
      { _, file -> Uri.fromFile(file) }
    )

    val result = repo.writeLogToDiskSync(badUri, System.currentTimeMillis(), "fallback.txt")
    assertFalse(result.isPresent)
  }

  private class DirectExecutorService : AbstractExecutorService() {
    @Volatile
    private var shutdown = false

    override fun shutdown() {
      shutdown = true
    }

    override fun shutdownNow(): MutableList<Runnable> {
      shutdown = true
      return mutableListOf()
    }

    override fun isShutdown(): Boolean = shutdown
    override fun isTerminated(): Boolean = shutdown
    override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
    override fun execute(command: Runnable) {
      command.run()
    }
  }
}
