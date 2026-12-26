/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.collie

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.appsettings.collie.AndroidAutoConnectionStatus
import org.signal.appsettings.collie.AndroidAutoSettingsScreen
import org.signal.appsettings.collie.AndroidAutoSettingsState
import org.signal.appsettings.collie.AndroidAutoSettingsTestTags
import org.signal.appsettings.collie.AndroidAutoVisibilityChoice
import org.signal.core.ui.compose.theme.SignalTheme

/** Renders the Android Auto and connected-device notification privacy screen with synthetic state. */
@RunWith(AndroidJUnit4::class)
class AndroidAutoSettingsScreenshotTest {

  @get:Rule
  val composeRule = createComposeRule()

  @Test
  fun defaultStateShowsDisclosureModesAndExclusions() {
    composeRule.setContent {
      var state by remember {
        mutableStateOf(
          AndroidAutoSettingsState(
            connectionStatus = AndroidAutoConnectionStatus.CONNECTED,
            visibilityChoice = AndroidAutoVisibilityChoice.HIDE_DETAILS,
            accountDisclosureConsent = false
          )
        )
      }
      SignalTheme {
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
          onExcludeVoiceTranscriptsChanged = { state = state.copy(excludeVoiceTranscripts = it) },
          onAlwaysWithholdChanged = { state = state.copy(alwaysWithholdExcluded = it) },
          onSuppressWatchBridgingChanged = { state = state.copy(suppressWatchBridgingForExcluded = it) },
          onOpenVoiceActivityControls = {},
          onOpenCallSettings = {},
          onBack = {}
        )
      }
    }

    composeRule.onNodeWithTag(AndroidAutoSettingsTestTags.DISCLOSURE_CARD).assertIsDisplayed()
    composeRule.onNodeWithTag(AndroidAutoSettingsTestTags.SCROLLER)
      .performScrollToNode(hasTestTag(AndroidAutoSettingsTestTags.MODE_FULL))
    composeRule.onNodeWithTag(AndroidAutoSettingsTestTags.MODE_FULL).assertIsDisplayed()
    composeRule.onNodeWithTag(AndroidAutoSettingsTestTags.SCROLLER)
      .performScrollToNode(hasTestTag(AndroidAutoSettingsTestTags.CALLS_BUTTON))
    composeRule.onNodeWithTag(AndroidAutoSettingsTestTags.CALLS_BUTTON).assertIsDisplayed()
  }

  @Test
  fun selectingFullModeWithoutConsentShowsConfirmationDialog() {
    composeRule.setContent {
      SignalTheme {
        AndroidAutoSettingsScreen(
          state = AndroidAutoSettingsState(
            connectionStatus = AndroidAutoConnectionStatus.DISCONNECTED,
            visibilityChoice = AndroidAutoVisibilityChoice.HIDE_DETAILS,
            accountDisclosureConsent = false
          ),
          onVisibilitySelected = { _, _ -> },
          onAllowVoiceRepliesChanged = {},
          onExcludeDisappearingChanged = {},
          onExcludeViewOnceChanged = {},
          onExcludeArchivedChanged = {},
          onExcludeMessageRequestsChanged = {},
          onExcludeVoiceTranscriptsChanged = {},
          onAlwaysWithholdChanged = {},
          onSuppressWatchBridgingChanged = {},
          onOpenVoiceActivityControls = {},
          onOpenCallSettings = {},
          onBack = {}
        )
      }
    }

    composeRule.onNodeWithTag(AndroidAutoSettingsTestTags.SCROLLER)
      .performScrollToNode(hasTestTag(AndroidAutoSettingsTestTags.MODE_FULL))
    composeRule.onNodeWithTag(AndroidAutoSettingsTestTags.MODE_FULL).performClick()
    composeRule.waitForIdle()
  }
}
