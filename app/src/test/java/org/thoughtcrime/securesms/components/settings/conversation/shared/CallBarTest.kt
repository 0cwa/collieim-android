/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.conversation.shared

import android.app.Application
import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.ui.CoreUiDependenciesRule
import org.signal.core.ui.compose.theme.SignalTheme
import org.thoughtcrime.securesms.R

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CallBarTest {

  private val application: Application = ApplicationProvider.getApplicationContext()
  private val context: Context = application

  @get:Rule
  val composeTestRule = createComposeRule()

  @get:Rule
  val coreUiDependenciesRule = CoreUiDependenciesRule(application)

  @Test
  fun `when calling is disabled, video and audio show disabled explanation while mute and search stay enabled`() {
    var videoClicks = 0
    var audioClicks = 0
    var muteClicks = 0
    var searchClicks = 0

    composeTestRule.setContent {
      SignalTheme {
        CallBar(
          state = CallBarState(
            isVideoAvailable = true,
            isAudioAvailable = true,
            isAudioSecure = true,
            isMuteAvailable = true,
            isSearchAvailable = true,
            isVideoEnabled = false,
            isAudioEnabled = false,
            isCallingDisabled = true
          ),
          onAddToStoryClick = {},
          onMessageClick = {},
          onVideoCallClick = { videoClicks++ },
          onAudioCallClick = { audioClicks++ },
          onMuteClick = { muteClicks++ },
          onMuteDurationSelected = {},
          onMuteUntilCustomTimeClick = {},
          onMuteMenuDismissed = {},
          onSearchClick = { searchClicks++ }
        )
      }
    }

    val reason = context.getString(R.string.CallPermissions__calling_disabled_on_device)
    composeTestRule.onNodeWithText(reason).assertIsDisplayed()

    val buttons = composeTestRule.onAllNodes(hasClickAction())
    assertEquals(4, buttons.fetchSemanticsNodes().size)
    assertEquals(reason, buttons[0].fetchSemanticsNode().config[SemanticsProperties.StateDescription])
    assertEquals(reason, buttons[1].fetchSemanticsNode().config[SemanticsProperties.StateDescription])
    buttons[0].performClick()
    buttons[1].performClick()
    buttons[2].performClick()
    buttons[3].performClick()

    assertEquals(0, videoClicks)
    assertEquals(0, audioClicks)
    assertEquals(1, muteClicks)
    assertEquals(1, searchClicks)
  }

  @Test
  fun `when no call buttons are available, disabled calling explanation is hidden`() {
    composeTestRule.setContent {
      SignalTheme {
        CallBar(
          state = CallBarState(
            isSearchAvailable = true,
            isVideoEnabled = false,
            isAudioEnabled = false,
            isCallingDisabled = true
          ),
          onAddToStoryClick = {},
          onMessageClick = {},
          onVideoCallClick = {},
          onAudioCallClick = {},
          onMuteClick = {},
          onMuteDurationSelected = {},
          onMuteUntilCustomTimeClick = {},
          onMuteMenuDismissed = {},
          onSearchClick = {}
        )
      }
    }

    val reason = context.getString(R.string.CallPermissions__calling_disabled_on_device)
    composeTestRule.onNodeWithText(reason).assertDoesNotExist()
  }
}
