/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.logsubmit

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.TextView
import androidx.core.view.descendants
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.button.MaterialButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.thoughtcrime.securesms.R
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(AndroidJUnit4::class)
class SubmitDebugLogDeviceTest {

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context get() = instrumentation.targetContext

  @Test
  fun localFirstDebugLogExportFlowAndScreenshots() {
    val tempLogFile = File(context.cacheDir, "device-test-saved-debug-log.txt").apply {
      if (exists()) delete()
    }

    try {
      ActivityScenario.launch(SubmitDebugLogActivity::class.java).use { scenario ->
        try {
          scenario.onActivity { activity ->
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            activity.window.decorView.postInvalidate()
          }
          awaitFrameCommitAndSettle(scenario, includeWebViewVisualState = false)

          await("Wait for debug log initial state and WebView DOM content to finish rendering") {
            var viewsReady = false
            scenario.onActivity { activity ->
              activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
              val infoBanner = activity.findViewById<View>(R.id.debug_log_info_banner)
              val saveButton = activity.findViewById<MaterialButton>(R.id.debug_log_save_button)
              val progressCard = activity.findViewById<View>(R.id.debug_log_progress_card)
              val logWebView = activity.findViewById<WebView>(R.id.debug_log_lines)
              viewsReady = infoBanner.visibility == View.VISIBLE &&
                saveButton.visibility == View.VISIBLE &&
                saveButton.isEnabled &&
                progressCard.visibility != View.VISIBLE &&
                logWebView.alpha >= 0.99f
            }
            viewsReady && queryWebViewBodyTextLength(scenario) > 100
          }

          scenario.onActivity { activity ->
            val infoBanner = activity.findViewById<View>(R.id.debug_log_info_banner)
            val saveButton = activity.findViewById<MaterialButton>(R.id.debug_log_save_button)
            val shareButton = activity.findViewById<MaterialButton>(R.id.debug_log_share_button)
            val supportLink = activity.findViewById<MaterialButton>(R.id.debug_log_support_link)

            assertEquals(View.VISIBLE, infoBanner.visibility)
            assertEquals(activity.getString(R.string.CollieDebugLog__save_button), saveButton.text.toString())
            assertEquals(View.VISIBLE, shareButton.visibility)
            assertEquals(activity.getString(R.string.CollieDebugLog__share_button), shareButton.text.toString())
            assertEquals(View.VISIBLE, supportLink.visibility)
            assertEquals(activity.getString(R.string.CollieDebugLog__open_support), supportLink.text.toString())

            val allText = collectVisibleText(activity.window.decorView)
            assertFalse(
              "Found prohibited online posting copy in hierarchy: $allText",
              allText.contains("posted online", ignoreCase = true)
            )
          }

          awaitFrameCommitAndSettle(scenario, includeWebViewVisualState = true)
          captureScreenshot(scenario, "after-debug-log-initial")

          val tempUri = Uri.fromFile(tempLogFile)
          scenario.onActivity { activity ->
            activity.onDiskSaveLocationReady(tempUri)
          }

          await("Wait for persistent saved-file card to appear") {
            var visible = false
            scenario.onActivity { activity ->
              val savedCard = activity.findViewById<View>(R.id.debug_log_saved_card)
              val progressCard = activity.findViewById<View>(R.id.debug_log_progress_card)
              visible = savedCard.visibility == View.VISIBLE && progressCard.visibility != View.VISIBLE
            }
            visible
          }

          assertTrue("Saved debug log file must exist and be non-empty", tempLogFile.exists() && tempLogFile.length() > 0L)

          scenario.onActivity { activity ->
            val savedTitle = activity.findViewById<TextView>(R.id.debug_log_saved_title)
            val savedSubtitle = activity.findViewById<TextView>(R.id.debug_log_saved_subtitle)
            val savedShare = activity.findViewById<MaterialButton>(R.id.debug_log_saved_share_button)
            val savedOpen = activity.findViewById<MaterialButton>(R.id.debug_log_saved_open_button)
            val savedCopy = activity.findViewById<MaterialButton>(R.id.debug_log_saved_copy_button)
            val infoSupportLink = activity.findViewById<MaterialButton>(R.id.debug_log_support_link)
            val savedSupportLink = activity.findViewById<MaterialButton>(R.id.debug_log_saved_support_link)

            assertEquals(activity.getString(R.string.CollieDebugLog__saved_title), savedTitle.text.toString())
            assertTrue(
              "Expected subtitle with filename and size separator, got: ${savedSubtitle.text}",
              savedSubtitle.text.toString().contains("·") && savedSubtitle.text.toString().contains(".txt")
            )
            assertEquals(View.VISIBLE, savedShare.visibility)
            assertEquals(View.VISIBLE, savedOpen.visibility)
            assertEquals(View.VISIBLE, savedCopy.visibility)
            assertEquals(View.GONE, infoSupportLink.visibility)
            assertEquals(View.VISIBLE, savedSupportLink.visibility)
          }

          awaitFrameCommitAndSettle(scenario, includeWebViewVisualState = false)
          captureScreenshot(scenario, "after-debug-log-saved")

          scenario.onActivity { activity ->
            val savedCopy = activity.findViewById<MaterialButton>(R.id.debug_log_saved_copy_button)
            savedCopy.performClick()
            assertEquals(activity.getString(R.string.CollieDebugLog__copied), savedCopy.text.toString())
          }
        } finally {
          scenario.onActivity { activity ->
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
          }
        }
      }
    } finally {
      tempLogFile.delete()
    }
  }

  private fun collectVisibleText(root: View): String {
    val builder = StringBuilder()
    if (root is ViewGroup) {
      for (view in root.descendants) {
        if (view is TextView && view.visibility == View.VISIBLE) {
          builder.append(view.text).append('\n')
        }
      }
    }
    return builder.toString()
  }

  private fun captureScreenshot(scenario: ActivityScenario<SubmitDebugLogActivity>, name: String) {
    var bitmap: Bitmap? = instrumentation.uiAutomation.takeScreenshot()
    if (bitmap == null) {
      scenario.onActivity { activity ->
        val decor = activity.window.decorView
        if (decor.width > 0 && decor.height > 0) {
          val fallback = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
          decor.draw(Canvas(fallback))
          bitmap = fallback
        }
      }
    }

    val captured = checkNotNull(bitmap) { "Failed to capture screenshot for $name" }
    try {
      val resolver = context.contentResolver
      val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/debug-log-screenshots/"
      resolver.delete(
        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
        "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
        arrayOf("$name.png", relativePath)
      )
      val uri = checkNotNull(
        resolver.insert(
          MediaStore.Downloads.EXTERNAL_CONTENT_URI,
          ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
          }
        )
      )
      checkNotNull(resolver.openOutputStream(uri)).use { out ->
        assertTrue(captured.compress(Bitmap.CompressFormat.PNG, 100, out))
      }
      resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    } finally {
      captured.recycle()
    }
  }

  private val visualStateRequestId = AtomicLong(1L)

  private fun queryWebViewBodyTextLength(scenario: ActivityScenario<SubmitDebugLogActivity>): Int {
    val length = AtomicInteger(0)
    val latch = CountDownLatch(1)
    scenario.onActivity { activity ->
      val logWebView = activity.findViewById<WebView>(R.id.debug_log_lines)
      logWebView.evaluateJavascript(
        "(function(){ return (document.body && document.body.innerText) ? document.body.innerText.length : 0; })()"
      ) { raw ->
        length.set(raw?.trim()?.trim('"')?.toIntOrNull() ?: 0)
        latch.countDown()
      }
    }
    latch.await(5, TimeUnit.SECONDS)
    return length.get()
  }

  private fun awaitFrameCommitAndSettle(
    scenario: ActivityScenario<SubmitDebugLogActivity>,
    includeWebViewVisualState: Boolean
  ) {
    if (includeWebViewVisualState) {
      val webViewLatch = CountDownLatch(1)
      val requestId = visualStateRequestId.getAndIncrement()
      scenario.onActivity { activity ->
        val logWebView = activity.findViewById<WebView>(R.id.debug_log_lines)
        logWebView.postVisualStateCallback(
          requestId,
          object : WebView.VisualStateCallback() {
            override fun onComplete(completedRequestId: Long) {
              if (completedRequestId == requestId) {
                webViewLatch.countDown()
              }
            }
          }
        )
        logWebView.invalidate()
      }
      webViewLatch.await(5, TimeUnit.SECONDS)
    }

    val frameCommitLatch = CountDownLatch(1)
    scenario.onActivity { activity ->
      activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
      val decor = activity.window.decorView
      if (Build.VERSION.SDK_INT >= 29) {
        decor.viewTreeObserver.registerFrameCommitCallback {
          frameCommitLatch.countDown()
        }
      } else {
        decor.post { frameCommitLatch.countDown() }
      }
      decor.postInvalidate()
    }
    frameCommitLatch.await(3, TimeUnit.SECONDS)

    instrumentation.waitForIdleSync()
    try {
      instrumentation.uiAutomation.waitForIdle(200, 3_000)
    } catch (_: TimeoutException) {
      // Fall through to the short compositor settle below if a cursor or animation keeps firing.
    }
    Thread.sleep(250)
  }

  private fun await(description: String, predicate: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
    while (System.nanoTime() < deadline) {
      if (predicate()) return
      Thread.sleep(150)
    }
    throw AssertionError("Timed out: $description")
  }
}
