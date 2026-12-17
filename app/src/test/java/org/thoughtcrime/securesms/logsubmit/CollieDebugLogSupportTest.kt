/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.logsubmit

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.testutil.LogRecorder
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class CollieDebugLogSupportTest {

  private lateinit var context: Application

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    Log.initialize(LogRecorder())
    File(context.cacheDir, CollieDebugLogSupport.SHARE_DIR_NAME).deleteRecursively()
  }

  @Test
  fun `support url matches Collie Desktop`() {
    assertEquals("https://collie.im/support", CollieDebugLogSupport.COLLIE_SUPPORT_URL)
  }

  @Test
  fun `default filename uses safe ASCII timestamp pattern`() {
    val name = CollieDebugLogSupport.createDefaultLogFilename(1_700_000_000_000L)

    assertTrue("Expected safe .txt filename, got: $name", Regex("^collie-debug-log-\\d{8}-\\d{6}\\.txt$").matches(name))
  }

  @Test
  fun `share directory stays inside app cacheDir and rejects path traversal`() {
    val shareDir = CollieDebugLogSupport.getShareDirectory(context)
    assertTrue(shareDir.canonicalPath.startsWith(context.cacheDir.canonicalPath + File.separator))

    val valid = CollieDebugLogSupport.resolveContainedShareFile(shareDir, "collie-debug-log-20261209-120000.txt")
    assertTrue(valid.canonicalPath.startsWith(shareDir.canonicalPath + File.separator))

    val badNames = listOf("../escape.txt", "sub/file.txt", "sub\\file.txt", "..", ".", "bad\nname.txt", "")
    for (bad in badNames) {
      var threw = false
      try {
        CollieDebugLogSupport.resolveContainedShareFile(shareDir, bad)
      } catch (_: IOException) {
        threw = true
      }
      assertTrue("Expected IOException for unsafe filename: $bad", threw)
    }
  }

  @Test
  fun `sanitizeDisplayName strips control characters, caps length to 255, and falls back cleanly`() {
    assertEquals(
      "collie-log 1.txt",
      CollieDebugLogSupport.sanitizeDisplayName("collie-log\r\n\t\u0007 1.txt", "fallback.txt")
    )
    assertEquals(
      "fallback.txt",
      CollieDebugLogSupport.sanitizeDisplayName("\n\r\u0000  ", "fallback.txt")
    )

    val oversizedRaw = "a".repeat(400) + ".txt"
    val sanitizedRaw = CollieDebugLogSupport.sanitizeDisplayName(oversizedRaw, "fallback.txt")
    assertEquals(255, sanitizedRaw.length)
    assertTrue(sanitizedRaw.length <= 255)

    val oversizedFallback = "b".repeat(300) + ".txt"
    val sanitizedFallback = CollieDebugLogSupport.sanitizeDisplayName("   \n\t", oversizedFallback)
    assertEquals(255, sanitizedFallback.length)
    assertTrue(sanitizedFallback.length <= 255)
  }

  @Test
  fun `resolveSavedLogMetadata uses provider columns and sanitizes name`() {
    val authority = "org.thoughtcrime.securesms.test.metadata"
    Robolectric.buildContentProvider(FakeMetadataProvider::class.java).create(authority)

    val uri = Uri.parse("content://$authority/good")
    val saved = CollieDebugLogSupport.resolveSavedLogMetadata(context, uri, "fallback.txt", 123L)

    assertEquals(uri, saved.uri)
    assertEquals("picked-log.txt", saved.displayName)
    assertEquals(4096L, saved.sizeBytes)
    assertEquals("picked-log.txt", saved.locationLabel)
  }

  @Test
  fun `resolveSavedLogMetadata falls back safely on SecurityException`() {
    val authority = "org.thoughtcrime.securesms.test.metadata.deny"
    Robolectric.buildContentProvider(ThrowingMetadataProvider::class.java).create(authority)

    val uri = Uri.parse("content://$authority/denied")
    val saved = CollieDebugLogSupport.resolveSavedLogMetadata(context, uri, "fallback-log.txt", 789L)

    assertEquals("fallback-log.txt", saved.displayName)
    assertEquals(789L, saved.sizeBytes)
    assertEquals("fallback-log.txt", saved.locationLabel)
  }

  @Test
  fun `createShareLogIntent sets ACTION_SEND chooser, text plain, ClipData, and read grant flag`() {
    val uri = Uri.parse("content://im.collie.fileprovider/debug_logs/collie-debug-log-20261209-120000.txt")
    val chooser = CollieDebugLogSupport.createShareLogIntent(context, uri, "collie-debug-log-20261209-120000.txt")

    assertEquals(Intent.ACTION_CHOOSER, chooser.action)
    assertTrue((chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)

    @Suppress("DEPRECATION")
    val inner = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
    assertNotNull(inner)
    assertEquals(Intent.ACTION_SEND, inner!!.action)
    assertEquals("text/plain", inner.type)
    @Suppress("DEPRECATION")
    assertEquals(uri, inner.getParcelableExtra(Intent.EXTRA_STREAM))
    assertEquals("collie-debug-log-20261209-120000.txt", inner.getStringExtra(Intent.EXTRA_SUBJECT))
    assertNotNull(inner.clipData)
    assertEquals(uri, inner.clipData!!.getItemAt(0).uri)
    assertTrue((inner.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
  }

  @Test
  fun `createOpenLogIntent sets ACTION_VIEW, text plain, and read grant flag`() {
    val uri = Uri.parse("content://documents/log.txt")
    val intent = CollieDebugLogSupport.createOpenLogIntent(uri)

    assertEquals(Intent.ACTION_VIEW, intent.action)
    assertEquals(uri, intent.data)
    assertEquals("text/plain", intent.type)
    assertTrue((intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
  }

  @Test
  fun `createEmailWithLogAttachmentIntent attaches local uri without remote url`() {
    val uri = Uri.parse("content://im.collie.fileprovider/debug_logs/collie-debug-log.txt")
    val chooser = CollieDebugLogSupport.createEmailWithLogAttachmentIntent(
      context = context,
      to = "support@collie.im",
      subject = "Support Request",
      body = "Issue body",
      attachmentUri = uri,
      displayName = "collie-debug-log.txt"
    )

    assertEquals(Intent.ACTION_CHOOSER, chooser.action)
    assertTrue((chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)

    @Suppress("DEPRECATION")
    val inner = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
    assertNotNull(inner)
    assertEquals(Intent.ACTION_SEND, inner!!.action)
    assertEquals("text/plain", inner.type)
    assertEquals(listOf("support@collie.im"), inner.getStringArrayExtra(Intent.EXTRA_EMAIL)?.toList())
    assertEquals("Support Request", inner.getStringExtra(Intent.EXTRA_SUBJECT))
    assertEquals("Issue body", inner.getStringExtra(Intent.EXTRA_TEXT))
    @Suppress("DEPRECATION")
    assertEquals(uri, inner.getParcelableExtra(Intent.EXTRA_STREAM))
    assertEquals(uri, inner.clipData?.getItemAt(0)?.uri)
    assertTrue((inner.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
  }

  @Test
  fun `openCollieSupport returns false cleanly when no browser handles intent`() {
    val throwingContext: Context = object : ContextWrapper(context) {
      override fun startActivity(intent: Intent?) {
        throw ActivityNotFoundException("No browser")
      }
    }

    assertFalse(CollieDebugLogSupport.openCollieSupport(throwingContext))
  }

  @Test
  fun `pruneStaleShareFiles removes expired txt and tmp files while keeping fresh share and in-flight tmp files`() {
    val shareDir = CollieDebugLogSupport.getShareDirectory(context)
    val now = 10_000_000L
    val maxAge = 60L * 60L * 1000L

    val staleFile = File(shareDir, "collie-debug-log-old.txt").apply {
      writeText("old")
      setLastModified(now - maxAge - 1_000L)
    }
    val staleTempFile = File(shareDir, "collie-debug-log-abandoned.tmp").apply {
      writeText("abandoned")
      setLastModified(now - maxAge - 1_000L)
    }
    val freshTempFile = File(shareDir, "collie-debug-log-inprogress.tmp").apply {
      writeText("tmp")
      setLastModified(now - 5_000L)
    }
    val freshFile = File(shareDir, "collie-debug-log-fresh.txt").apply {
      writeText("fresh")
      setLastModified(now - 5_000L)
    }

    CollieDebugLogSupport.pruneStaleShareFiles(context, maxAgeMs = maxAge, nowMillis = now)

    assertFalse(staleFile.exists())
    assertFalse(staleTempFile.exists())
    assertTrue("Fresh in-flight .tmp file must not be pruned", freshTempFile.exists())
    assertTrue(freshFile.exists())
  }

  @Test
  fun `createTempShareFile and finalizeTempShareFile coordinate unique temp files and lock cleanup clears all`() {
    val shareDir = CollieDebugLogSupport.getShareDirectory(context)
    val priorTxt = File(shareDir, "collie-debug-log-20261209-100000.txt").apply { writeText("old") }

    val temp1 = CollieDebugLogSupport.createTempShareFile(shareDir)
    val temp2 = CollieDebugLogSupport.createTempShareFile(shareDir)
    assertTrue(temp1 != temp2)
    assertTrue(temp1.name.endsWith(".tmp"))
    assertTrue(temp2.name.endsWith(".tmp"))
    temp1.writeText("export-1")
    temp2.writeText("export-2")

    val finalized = CollieDebugLogSupport.finalizeTempShareFile(shareDir, temp1, "collie-debug-log-20261209-120000.txt")
    assertFalse("Prior .txt share file must be removed on finalize", priorTxt.exists())
    assertTrue("Concurrent in-flight .tmp must be preserved during finalize", temp2.exists())
    assertTrue(finalized.exists())
    assertEquals("export-1", finalized.readText())

    CollieDebugLogSupport.clearShareDirectory(context)
    assertFalse(finalized.exists())
    assertFalse("clearShareDirectory(context) must wipe even in-flight .tmp on lock", temp2.exists())
  }

  class FakeMetadataProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
      uri: Uri,
      projection: Array<out String>?,
      selection: String?,
      selectionArgs: Array<out String>?,
      sortOrder: String?
    ): Cursor {
      return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
        addRow(arrayOf("picked-log\n.txt", 4096L))
      }
    }

    override fun getType(uri: Uri): String = "text/plain"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
  }

  class ThrowingMetadataProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
      uri: Uri,
      projection: Array<out String>?,
      selection: String?,
      selectionArgs: Array<out String>?,
      sortOrder: String?
    ): Cursor {
      throw SecurityException("Access denied")
    }

    override fun getType(uri: Uri): String = "text/plain"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
  }
}
