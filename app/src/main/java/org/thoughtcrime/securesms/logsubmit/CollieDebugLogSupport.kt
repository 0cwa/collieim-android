/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.logsubmit

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.R
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Metadata for a locally exported debug log file.
 *
 * Intentionally carries only lightweight metadata (never the log contents) so it is safe to retain
 * in ViewModel state, clipboards, and Intent extras.
 */
data class SavedDebugLog(
  @JvmField val uri: Uri,
  @JvmField val displayName: String,
  @JvmField val sizeBytes: Long,
  @JvmField val locationLabel: String
)

/**
 * Collie local-first debug log export, temporary share-file hygiene, and support intent helpers.
 */
object CollieDebugLogSupport {

  private val TAG = Log.tag(CollieDebugLogSupport::class.java)

  const val COLLIE_SUPPORT_URL = "https://collie.im/support"
  const val SHARE_DIR_NAME = "debug-logs"
  const val DEFAULT_STALE_MAX_AGE_MS = 60L * 60L * 1000L

  private const val FILENAME_PREFIX = "collie-debug-log-"
  private const val FILENAME_EXTENSION = ".txt"
  private const val TEMP_EXTENSION = ".tmp"
  private const val MAX_DISPLAY_NAME_LENGTH = 255
  private val SHARE_DIR_LOCK = Any()
  private val SAFE_FILENAME_REGEX = Regex("^[A-Za-z0-9._-]+$")
  private val CONTROL_CHARS_REGEX = Regex("[\\p{Cc}\\p{Cf}]+")
  private val WHITESPACE_RUN_REGEX = Regex("\\s+")

  /**
   * Generates a safe ASCII filename of the form `collie-debug-log-<yyyyMMdd-HHmmss>.txt`.
   */
  @JvmStatic
  @JvmOverloads
  fun createDefaultLogFilename(nowMillis: Long = System.currentTimeMillis()): String {
    val formatter = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).apply {
      timeZone = TimeZone.getTimeZone("UTC")
    }
    return "$FILENAME_PREFIX${formatter.format(Date(nowMillis))}$FILENAME_EXTENSION"
  }

  /**
   * Returns the app-private cache directory (`cacheDir/debug-logs`) used for temporary share files,
   * creating it if needed and verifying canonical-path containment within `context.cacheDir`.
   */
  @JvmStatic
  @Throws(IOException::class)
  fun getShareDirectory(context: Context): File {
    val cacheRoot = context.cacheDir.canonicalFile
    val shareDir = File(cacheRoot, SHARE_DIR_NAME)
    if (!shareDir.exists() && !shareDir.mkdirs() && !shareDir.isDirectory) {
      throw IOException("Failed to create debug log share directory")
    }
    val canonicalShareDir = shareDir.canonicalFile
    val cacheRootPath = cacheRoot.path
    val expectedPrefix = if (cacheRootPath.endsWith(File.separator)) cacheRootPath else cacheRootPath + File.separator
    if (!canonicalShareDir.path.startsWith(expectedPrefix) || !canonicalShareDir.isDirectory) {
      throw IOException("Debug log share directory failed containment check")
    }
    return canonicalShareDir
  }

  /**
   * Resolves [fileName] strictly inside [shareDir], rejecting path traversal or unsafe names.
   */
  @JvmStatic
  @Throws(IOException::class)
  fun resolveContainedShareFile(shareDir: File, fileName: String): File {
    if (fileName.isBlank() ||
      fileName == "." ||
      fileName == ".." ||
      fileName.contains('/') ||
      fileName.contains('\\') ||
      fileName.contains("..") ||
      !SAFE_FILENAME_REGEX.matches(fileName)
    ) {
      throw IOException("Invalid debug log filename")
    }
    val canonicalDir = shareDir.canonicalFile
    val candidate = File(canonicalDir, fileName).canonicalFile
    val dirPath = canonicalDir.path
    val expectedPrefix = if (dirPath.endsWith(File.separator)) dirPath else dirPath + File.separator
    if (!candidate.path.startsWith(expectedPrefix)) {
      throw IOException("Debug log file escaped share directory")
    }
    return candidate
  }

  /**
   * Restricts file permissions to owner read/write only (`0600`).
   */
  @JvmStatic
  fun applyRestrictivePermissions(file: File) {
    file.setReadable(false, false)
    file.setReadable(true, true)
    file.setWritable(false, false)
    file.setWritable(true, true)
    file.setExecutable(false, false)
  }

  /**
   * Creates a unique temporary share file inside [shareDir] with restrictive (`0600`) permissions
   * applied immediately before any log bytes are written.
   */
  @JvmStatic
  @Throws(IOException::class)
  fun createTempShareFile(shareDir: File): File {
    val canonicalDir = shareDir.canonicalFile
    val dirPath = canonicalDir.path
    val expectedPrefix = if (dirPath.endsWith(File.separator)) dirPath else dirPath + File.separator
    val tempFile = File.createTempFile(FILENAME_PREFIX, TEMP_EXTENSION, canonicalDir)
    val canonicalTemp = tempFile.canonicalFile
    if (!canonicalTemp.path.startsWith(expectedPrefix)) {
      tempFile.delete()
      throw IOException("Temporary debug log file escaped share directory")
    }
    applyRestrictivePermissions(canonicalTemp)
    return canonicalTemp
  }

  /**
   * Under [SHARE_DIR_LOCK], removes prior finalized share files in [shareDir] (without disturbing
   * concurrent in-flight `.tmp` files), renames [tempFile] to [preferredFileName], and reapplies
   * restrictive (`0600`) permissions.
   */
  @JvmStatic
  @Throws(IOException::class)
  fun finalizeTempShareFile(shareDir: File, tempFile: File, preferredFileName: String): File {
    synchronized(SHARE_DIR_LOCK) {
      val canonicalDir = shareDir.canonicalFile
      val canonicalTemp = tempFile.canonicalFile
      val dirPath = canonicalDir.path
      val expectedPrefix = if (dirPath.endsWith(File.separator)) dirPath else dirPath + File.separator
      if (!canonicalTemp.path.startsWith(expectedPrefix) || !canonicalTemp.isFile) {
        throw IOException("Temporary debug log file is missing or escaped share directory")
      }

      clearShareDirectoryLocked(
        canonicalDir = canonicalDir,
        excludeCanonicalFile = canonicalTemp,
        preserveInFlightTempFiles = true
      )

      val finalFile = resolveContainedShareFile(canonicalDir, preferredFileName)
      applyRestrictivePermissions(canonicalTemp)
      if (!canonicalTemp.renameTo(finalFile)) {
        throw IOException("Failed to rename temporary debug log share file")
      }
      applyRestrictivePermissions(finalFile)
      return finalFile
    }
  }

  /**
   * Deletes all existing files in `cacheDir/debug-logs` (verifying canonical containment) under
   * [SHARE_DIR_LOCK] without creating the directory if absent.
   */
  @JvmStatic
  fun clearShareDirectory(context: Context) {
    synchronized(SHARE_DIR_LOCK) {
      val cacheRoot = try {
        context.cacheDir.canonicalFile
      } catch (e: IOException) {
        Log.w(TAG, "Failed to resolve cacheDir for cleanup", e)
        return
      }
      val shareDir = File(cacheRoot, SHARE_DIR_NAME)
      if (!shareDir.isDirectory) return

      val canonicalDir = try {
        shareDir.canonicalFile
      } catch (e: IOException) {
        Log.w(TAG, "Failed to resolve canonical share directory", e)
        return
      }
      val cacheRootPath = cacheRoot.path
      val cachePrefix = if (cacheRootPath.endsWith(File.separator)) cacheRootPath else cacheRootPath + File.separator
      if (!canonicalDir.path.startsWith(cachePrefix)) {
        Log.w(TAG, "Refusing to clear share directory outside cacheDir")
        return
      }

      clearShareDirectoryLocked(
        canonicalDir = canonicalDir,
        excludeCanonicalFile = null,
        preserveInFlightTempFiles = false
      )
    }
  }

  /**
   * Deletes all existing files in [shareDir] (verifying canonical containment) under [SHARE_DIR_LOCK].
   */
  @JvmStatic
  fun clearShareDirectory(shareDir: File) {
    synchronized(SHARE_DIR_LOCK) {
      if (!shareDir.isDirectory) return
      val canonicalDir = try {
        shareDir.canonicalFile
      } catch (e: IOException) {
        Log.w(TAG, "Failed to resolve canonical share directory", e)
        return
      }
      clearShareDirectoryLocked(
        canonicalDir = canonicalDir,
        excludeCanonicalFile = null,
        preserveInFlightTempFiles = false
      )
    }
  }

  private fun clearShareDirectoryLocked(
    canonicalDir: File,
    excludeCanonicalFile: File?,
    preserveInFlightTempFiles: Boolean
  ) {
    val dirPath = canonicalDir.path
    val expectedPrefix = if (dirPath.endsWith(File.separator)) dirPath else dirPath + File.separator
    val files = canonicalDir.listFiles() ?: return
    for (file in files) {
      try {
        val canonicalFile = file.canonicalFile
        if (!canonicalFile.path.startsWith(expectedPrefix) || !canonicalFile.isFile) continue
        if (excludeCanonicalFile != null && canonicalFile == excludeCanonicalFile) continue
        if (preserveInFlightTempFiles && canonicalFile.name.endsWith(TEMP_EXTENSION)) continue
        if (!canonicalFile.delete()) {
          Log.w(TAG, "Failed to delete previous share file: ${canonicalFile.name}")
        }
      } catch (e: IOException) {
        Log.w(TAG, "Failed to inspect share file during cleanup", e)
      }
    }
  }

  /**
   * Prunes temporary share files (`.txt` and stale `.tmp`) in `cacheDir/debug-logs` older than
   * [maxAgeMs] (default 1 hour) under [SHARE_DIR_LOCK], leaving freshly created in-flight `.tmp`
   * files untouched.
   */
  @JvmStatic
  @JvmOverloads
  fun pruneStaleShareFiles(
    context: Context,
    maxAgeMs: Long = DEFAULT_STALE_MAX_AGE_MS,
    nowMillis: Long = System.currentTimeMillis()
  ) {
    synchronized(SHARE_DIR_LOCK) {
      val cacheRoot = try {
        context.cacheDir.canonicalFile
      } catch (e: IOException) {
        Log.w(TAG, "Failed to resolve cacheDir for pruning", e)
        return
      }
      val shareDir = File(cacheRoot, SHARE_DIR_NAME)
      if (!shareDir.isDirectory) return

      val canonicalDir = try {
        shareDir.canonicalFile
      } catch (e: IOException) {
        Log.w(TAG, "Failed to resolve shareDir for pruning", e)
        return
      }
      val cacheRootPath = cacheRoot.path
      val cachePrefix = if (cacheRootPath.endsWith(File.separator)) cacheRootPath else cacheRootPath + File.separator
      if (!canonicalDir.path.startsWith(cachePrefix)) {
        Log.w(TAG, "Refusing to prune outside cacheDir")
        return
      }

      val dirPath = canonicalDir.path
      val dirPrefix = if (dirPath.endsWith(File.separator)) dirPath else dirPath + File.separator
      val files = canonicalDir.listFiles() ?: return
      for (file in files) {
        try {
          val canonicalFile = file.canonicalFile
          if (!canonicalFile.path.startsWith(dirPrefix) || !canonicalFile.isFile) continue
          val ageMs = nowMillis - canonicalFile.lastModified()
          if (maxAgeMs <= 0L || ageMs >= maxAgeMs) {
            if (!canonicalFile.delete()) {
              Log.w(TAG, "Failed to prune stale debug log file: ${canonicalFile.name}")
            }
          }
        } catch (e: IOException) {
          Log.w(TAG, "Failed to inspect file during stale log pruning", e)
        }
      }
    }
  }

  /**
   * Builds a chooser intent for sharing a local plain-text debug log file.
   */
  @JvmStatic
  fun createShareLogIntent(context: Context, uri: Uri, displayName: String): Intent {
    val safeName = sanitizeDisplayName(displayName, createDefaultLogFilename())
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
      type = "text/plain"
      putExtra(Intent.EXTRA_STREAM, uri)
      putExtra(Intent.EXTRA_SUBJECT, safeName)
      clipData = ClipData.newRawUri(safeName, uri)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return Intent.createChooser(sendIntent, context.getString(R.string.CollieDebugLog__share_chooser_title)).apply {
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
  }

  /**
   * Builds an intent to open a saved plain-text debug log file in a local text viewer.
   */
  @JvmStatic
  fun createOpenLogIntent(uri: Uri): Intent {
    return Intent(Intent.ACTION_VIEW).apply {
      setDataAndType(uri, "text/plain")
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
  }

  /**
   * Builds a chooser intent to send a support email with a local `.txt` debug log attached.
   */
  @JvmStatic
  fun createEmailWithLogAttachmentIntent(
    context: Context,
    to: String,
    subject: String,
    body: String,
    attachmentUri: Uri,
    displayName: String
  ): Intent {
    val safeName = sanitizeDisplayName(displayName, createDefaultLogFilename())
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
      type = "text/plain"
      putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
      putExtra(Intent.EXTRA_SUBJECT, subject)
      putExtra(Intent.EXTRA_TEXT, body)
      putExtra(Intent.EXTRA_STREAM, attachmentUri)
      clipData = ClipData.newRawUri(safeName, attachmentUri)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return Intent.createChooser(sendIntent, context.getString(R.string.CollieDebugLog__email_chooser_title)).apply {
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
  }

  /**
   * Opens [COLLIE_SUPPORT_URL] in an external browser, returning `false` cleanly if no browser is
   * available.
   */
  @JvmStatic
  fun openCollieSupport(context: Context): Boolean {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(COLLIE_SUPPORT_URL)).apply {
      if (context !is Activity) {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
    }
    return try {
      context.startActivity(intent)
      true
    } catch (e: ActivityNotFoundException) {
      Log.w(TAG, "No activity available to open Collie support URL", e)
      false
    }
  }

  /**
   * Launches [SubmitDebugLogActivity] to view, save, or share the local debug log.
   */
  @JvmStatic
  fun openDebugLogActivity(context: Context) {
    val intent = Intent(context, SubmitDebugLogActivity::class.java).apply {
      if (context !is Activity) {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
    }
    context.startActivity(intent)
  }

  /**
   * Strips control characters, format characters, and newlines from a display name and caps it at
   * 255 characters, falling back to [fallback] if the result is empty.
   */
  @JvmStatic
  fun sanitizeDisplayName(raw: String?, fallback: String): String {
    val cleaned = raw
      ?.replace(CONTROL_CHARS_REGEX, "")
      ?.replace(WHITESPACE_RUN_REGEX, " ")
      ?.trim()
      ?.take(MAX_DISPLAY_NAME_LENGTH)
      ?.trimEnd()
    if (!cleaned.isNullOrEmpty()) {
      return cleaned
    }
    val cleanedFallback = fallback
      .replace(CONTROL_CHARS_REGEX, "")
      .replace(WHITESPACE_RUN_REGEX, " ")
      .trim()
      .take(MAX_DISPLAY_NAME_LENGTH)
      .trimEnd()
    return cleanedFallback.ifEmpty { createDefaultLogFilename() }
  }

  /**
   * Safely resolves display name and byte size for a saved debug log [uri], falling back to
   * [fallbackName] and [writtenBytes] if the provider omits or denies metadata queries.
   */
  @JvmStatic
  fun resolveSavedLogMetadata(
    context: Context,
    uri: Uri,
    fallbackName: String,
    writtenBytes: Long
  ): SavedDebugLog {
    var queriedName: String? = null
    var queriedSize: Long = -1L

    try {
      context.contentResolver.query(
        uri,
        arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
        null,
        null,
        null
      )?.use { cursor ->
        if (cursor.moveToFirst()) {
          val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
          if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
            queriedName = cursor.getString(nameIdx)
          }
          val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
          if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
            queriedSize = cursor.getLong(sizeIdx)
          }
        }
      }
    } catch (e: SecurityException) {
      Log.w(TAG, "Unable to query metadata for saved debug log URI", e)
    } catch (e: RuntimeException) {
      Log.w(TAG, "Failed to query metadata for saved debug log URI", e)
    }

    val safeName = sanitizeDisplayName(queriedName, fallbackName)
    val safeSize = if (queriedSize >= 0L) queriedSize else writtenBytes.coerceAtLeast(0L)
    return SavedDebugLog(
      uri = uri,
      displayName = safeName,
      sizeBytes = safeSize,
      locationLabel = safeName
    )
  }
}
