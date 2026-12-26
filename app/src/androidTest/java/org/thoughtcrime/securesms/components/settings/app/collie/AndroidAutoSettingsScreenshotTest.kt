/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.collie

import android.content.ContentValues
import android.graphics.Bitmap
import android.os.Environment
import android.provider.MediaStore
import android.view.ContextThemeWrapper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.appsettings.collie.AndroidAutoConnectionStatus
import org.signal.appsettings.collie.AndroidAutoSettingsScreen
import org.signal.appsettings.collie.AndroidAutoSettingsState
import org.signal.appsettings.collie.AndroidAutoSettingsTestTags
import org.signal.appsettings.collie.AndroidAutoVisibilityChoice
import org.signal.core.ui.R as CoreUiR
import org.signal.core.ui.compose.theme.SignalTheme

/**
 * Renders the Android Auto and connected-device notification privacy screen across Light, Dark,
 * Pure Black, and Consent Dialog states, and captures API 35 PNG evidence into Downloads.
 */
@RunWith(AndroidJUnit4::class)
class AndroidAutoSettingsScreenshotTest {

  @get:Rule
  val composeRule = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun lightModeDefaultStateAndScrollControls() {
    renderScreen(isDarkMode = false, isPureBlack = false)

    composeRule.onNodeWithTag(AndroidAutoSettingsTestTags.DISCLOSURE_CARD).assertIsDisplayed()
    captureScreenshot("android-auto-light.png")

    composeRule.onNodeWithTag(AndroidAutoSettingsTestTags.SCROLLER)
      .performScrollToNode(hasTestTag(AndroidAutoSettingsTestTags.MODE_FULL))
    composeRule.onNodeWithTag(AndroidAutoSettingsTestTags.MODE_FULL).assertIsDisplayed()
    composeRule.onNodeWithTag(AndroidAutoSettingsTestTags.SCROLLER)
      .performScrollToNode(hasTestTag(AndroidAutoSettingsTestTags.CALLS_BUTTON))
    composeRule.onNodeWithTag(AndroidAutoSettingsTestTags.CALLS_BUTTON).assertIsDisplayed()
  }

  @Test
  fun darkModeExclusionsAndWatchControls() {
    renderScreen(isDarkMode = true, isPureBlack = false)

    composeRule.onNodeWithTag(AndroidAutoSettingsTestTags.SCROLLER)
      .performScrollToNode(hasTestTag(AndroidAutoSettingsTestTags.SUPPRESS_WATCH))
    composeRule.onNodeWithTag(AndroidAutoSettingsTestTags.SUPPRESS_WATCH).assertIsDisplayed()
    captureScreenshot("android-auto-dark.png")
  }

  @Test
  fun pureBlackModeDefaultState() {
    renderScreen(isDarkMode = true, isPureBlack = true)

    composeRule.onNodeWithTag(AndroidAutoSettingsTestTags.DISCLOSURE_CARD).assertIsDisplayed()
    captureScreenshot("android-auto-pure-black.png")
  }

  @Test
  fun selectingFullModeWithoutConsentShowsConfirmationDialog() {
    renderScreen(
      isDarkMode = true,
      isPureBlack = false,
      connectionStatus = AndroidAutoConnectionStatus.DISCONNECTED
    )

    composeRule.onNodeWithTag(AndroidAutoSettingsTestTags.SCROLLER)
      .performScrollToNode(hasTestTag(AndroidAutoSettingsTestTags.MODE_FULL))
    composeRule.onNodeWithTag(AndroidAutoSettingsTestTags.MODE_FULL).performClick()
    composeRule.waitForIdle()
    captureScreenshot("android-auto-consent-dialog.png", captureDialog = true)
  }

  private fun renderScreen(
    isDarkMode: Boolean,
    isPureBlack: Boolean,
    connectionStatus: AndroidAutoConnectionStatus = AndroidAutoConnectionStatus.CONNECTED
  ) {
    composeRule.setContent {
      val baseContext = LocalContext.current
      val themedContext = remember(baseContext, isPureBlack) {
        if (isPureBlack) {
          ContextThemeWrapper(baseContext, CoreUiR.style.ThemeOverlay_Collie_PureBlack)
        } else {
          baseContext
        }
      }
      var state by remember {
        mutableStateOf(
          AndroidAutoSettingsState(
            connectionStatus = connectionStatus,
            visibilityChoice = AndroidAutoVisibilityChoice.HIDE_DETAILS,
            accountDisclosureConsent = false
          )
        )
      }
      CompositionLocalProvider(LocalContext provides themedContext) {
        SignalTheme(isDarkMode = isDarkMode, useDynamicColors = false) {
          AndroidAutoSettingsScreen(
            state = state,
            onVisibilitySelected = { choice, consented ->
              state = state.copy(visibilityChoice = choice, accountDisclosureConsent = consented)
            },
            onAllowVoiceRepliesChanged = { state = state.copy(allowVoiceReplies = it) },
            onExcludeDisappearingChanged = { state = state.copy(excludeDisappearing = it) },
            onExcludeViewOnceChanged = { state = state.copy(excludeViewOnce = it) },
            onExcludeArchivedChanged = { state = state.copy(excludeArchived = it) },
            onExcludeMessageRequestsChanged = { state = state.copy(excludeMessageRequests = it) },
            onAlwaysWithholdChanged = { state = state.copy(alwaysWithholdExcluded = it) },
            onSuppressWatchBridgingChanged = { state = state.copy(suppressWatchBridgingForExcluded = it) },
            onOpenVoiceActivityControls = {},
            onOpenCallSettings = {},
            onBack = {}
          )
        }
      }
    }
  }

  private fun captureScreenshot(filename: String, captureDialog: Boolean = false) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val secureFlag = WindowManager.LayoutParams.FLAG_SECURE
    var wasSecure = false
    instrumentation.runOnMainSync {
      val window = composeRule.activity.window
      wasSecure = window.attributes.flags and secureFlag != 0
      if (wasSecure) {
        window.clearFlags(secureFlag)
        window.decorView.postInvalidateOnAnimation()
      }
    }
    try {
      composeRule.waitForIdle()
      val node = if (captureDialog) composeRule.onNode(isDialog()) else composeRule.onRoot()
      val bitmap = node.captureToImage().asAndroidBitmap()
      try {
        val resolver = instrumentation.targetContext.contentResolver
        resolver.delete(
          MediaStore.Downloads.EXTERNAL_CONTENT_URI,
          "${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
          arrayOf(filename)
        )
        val uri = checkNotNull(
          resolver.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
              put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
              put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
              put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
          )
        )
        checkNotNull(resolver.openOutputStream(uri)).use { out ->
          assertTrue("Failed to compress $filename", bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
        }
      } finally {
        bitmap.recycle()
      }
    } finally {
      if (wasSecure) {
        instrumentation.runOnMainSync {
          composeRule.activity.window.addFlags(secureFlag)
        }
      }
    }
  }
}
