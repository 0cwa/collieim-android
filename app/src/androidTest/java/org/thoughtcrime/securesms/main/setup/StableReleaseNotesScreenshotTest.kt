/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.main.setup

import android.content.Context
import android.content.ContentValues
import android.graphics.Bitmap
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.core.ui.compose.theme.SignalTheme
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.testing.SignalActivityRule
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Renders the Stable release UI from an offline prepared-release fixture without touching app state. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 35, maxSdkVersion = 35)
class StableReleaseNotesScreenshotTest {
  @get:Rule val harness = SignalActivityRule(othersCount = 0, networkEnabled = false)
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context: Context get() = instrumentation.targetContext

  @Test
  fun stableHotfixShowsSettingsFixAndRoundSync() {
    val release = context.assets.open("${ProjectLog.ASSET_DIR}/${ProjectLog.RELEASES_DIR}/stable/8.37.3-2.txt")
      .bufferedReader().use { it.readText() }
    val notes = ProjectLog.notes(listOf(release), emptyList(), "8.37.3-2", prepared = true)
    assertEquals(CollieReleaseNotes.STABLE_8_37_3_2, notes.current.highlightsId)

    compose.setContent {
      SignalTheme {
        WhatsNewContent(
          notes = notes,
          startTab = WhatsNewTab.THIS_UPDATE,
          onBack = {},
          onReleaseAction = {},
          onFullNotes = {},
          onSupport = {},
          onOpenPullRequest = {},
          onHighlightsSeen = {}
        )
      }
    }

    compose.onNodeWithText(context.getString(R.string.CollieWhatsNew__settings_crash_fix_title)).assertIsDisplayed()
    compose.onNodeWithText(context.getString(R.string.CollieWhatsNew__round_sync_title)).assertIsDisplayed()
    saveScreenshot("stable-hotfix-whats-new")
  }

  @Test
  fun stableReleaseActionOpensWhatsNewHighlightsAndCapturesBothScreens() {
    val notes = ProjectLog.notes(
      releaseFiles = listOf(
        "version: 8.36.3-3\ndate: 2026-11-26\nhighlights: ${CollieReleaseNotes.STABLE_8_36_3_3}\n\nSynthetic offline Stable release fixture."
      ),
      unreleasedFiles = emptyList(),
      installedVersion = "8.36.3-3",
      prepared = true
    )
    assertEquals(ProjectLog.CurrentKind.RELEASE, notes.current.kind)
    assertEquals(CollieReleaseNotes.STABLE_8_36_3_3, notes.current.highlightsId)

    compose.setContent {
      SignalTheme {
        var showWhatsNew by remember { mutableStateOf(false) }
        if (showWhatsNew) {
          WhatsNewContent(
            notes = notes,
            startTab = WhatsNewTab.THIS_UPDATE,
            onBack = {},
            onReleaseAction = {},
            onFullNotes = {},
            onSupport = {},
            onOpenPullRequest = {},
            onHighlightsSeen = {}
          )
        } else {
          Column(Modifier.fillMaxSize().padding(24.dp)) {
            ProblemBanner(
              problem = Problem.RELEASE_ACTION,
              onFix = { showWhatsNew = true },
              onDismiss = null,
              contentPadding = PaddingValues(0.dp),
              releaseAction = CollieReleaseNotes.edition(notes.current.highlightsId)?.action
            )
          }
        }
      }
    }

    val action = requireNotNull(CollieReleaseNotes.edition(notes.current.highlightsId)?.action)
    compose.onNodeWithText(context.getString(action.title)).assertIsDisplayed()
    saveScreenshot("stable-release-action")

    compose.onNodeWithText(context.getString(action.button)).assertIsDisplayed().performClick()
    compose.onNodeWithText(context.getString(R.string.CollieWhatsNew__heading)).assertIsDisplayed()
    compose.onNodeWithText(context.getString(R.string.CollieWhatsNew__stable_setup_title)).assertIsDisplayed()
    saveScreenshot("stable-whats-new-highlights")
  }

  private fun saveScreenshot(name: String) {
    compose.waitForIdle()
    // Compose semantics can be ready before the first frame reaches the window.
    val frameCommitted = CountDownLatch(1)
    val callback = Runnable { frameCommitted.countDown() }
    val decor = compose.activity.window.decorView
    compose.runOnUiThread {
      assertTrue("Release notice must use hardware rendering", decor.isHardwareAccelerated)
      decor.viewTreeObserver.registerFrameCommitCallback(callback)
      decor.postInvalidateOnAnimation()
    }
    try {
      assertTrue("Release notice did not submit a rendered frame", frameCommitted.await(15, TimeUnit.SECONDS))
    } finally {
      compose.runOnUiThread {
        val observer = decor.viewTreeObserver
        if (observer.isAlive) observer.unregisterFrameCommitCallback(callback)
      }
    }
    instrumentation.uiAutomation.waitForIdle(500, 5_000)
    val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "Could not capture $name" }
    val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/collie-release-notes/"
    try {
      val resolver = context.contentResolver
      resolver.delete(
        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
        "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
        arrayOf("$name.png", relativePath)
      )
      val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.png")
        put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
        put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
      })) { "Could not create $name screenshot" }
      resolver.openOutputStream(uri).use { stream ->
        checkNotNull(stream) { "Could not open $name screenshot" }
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) { "Could not encode $name screenshot" }
      }
      check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
    } finally {
      bitmap.recycle()
    }
  }
}
