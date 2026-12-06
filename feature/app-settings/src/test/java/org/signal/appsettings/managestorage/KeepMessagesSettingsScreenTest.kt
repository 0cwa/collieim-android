/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.appsettings.managestorage

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.font.FontStyle
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.storage.KeepMessagesDuration

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class KeepMessagesSettingsScreenTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val events = mutableListOf<KeepMessagesSettingsEvent>()

  @Test
  fun `clicking the navigation icon emits NavigateBackClicked`() {
    setContent(KeepMessagesSettingsState())

    composeTestRule.onNodeWithContentDescription("Close").performClick()

    assertThat(events).containsExactly(KeepMessagesSettingsEvent.NavigateBackClicked)
  }

  @Test
  fun `picking a duration emits DurationSelected`() {
    setContent(KeepMessagesSettingsState())

    composeTestRule.onNodeWithTag(KeepMessagesSettingsTestTags.ROW_DURATION_PREFIX + KeepMessagesDuration.THIRTY_DAYS.name).performClick()

    assertThat(events).containsExactly(KeepMessagesSettingsEvent.DurationSelected(KeepMessagesDuration.THIRTY_DAYS))
  }

  @Test
  fun `confirming the duration emits only DurationConfirmed`() {
    setContent(KeepMessagesSettingsState(dialog = KeepMessagesSettingsState.Dialog.ConfirmDuration(KeepMessagesDuration.THIRTY_DAYS)))

    composeTestRule.onNodeWithText("older than 30 days", substring = true).assertIsDisplayed()
    composeTestRule.onNodeWithText("Delete").performClick()

    assertThat(events).containsExactly(KeepMessagesSettingsEvent.DurationConfirmed)
  }

  @Test
  fun `cancelling the confirmation emits DialogDismissed`() {
    setContent(KeepMessagesSettingsState(dialog = KeepMessagesSettingsState.Dialog.ConfirmDuration(KeepMessagesDuration.THIRTY_DAYS)))

    composeTestRule.onNodeWithText("Cancel").performClick()

    assertThat(events).containsExactly(KeepMessagesSettingsEvent.DialogDismissed)
  }

  @Test
  fun `custom duration is hidden when allowCustomDuration is false`() {
    setContent(KeepMessagesSettingsState(allowCustomDuration = false))

    composeTestRule.onNodeWithText("Custom duration").assertDoesNotExist()
  }

  @Test
  fun `custom duration rejects zero and submits positive days`() {
    setContent(KeepMessagesSettingsState(allowCustomDuration = true))

    composeTestRule.onNodeWithText("Custom duration").performClick()
    val days = composeTestRule.onNodeWithText("Number of days")
    val apply = composeTestRule.onNodeWithText("OK")

    days.performTextReplacement("0")
    apply.assertIsNotEnabled()

    days.performTextReplacement("14")
    apply.performClick()

    assertThat(events).containsExactly(KeepMessagesSettingsEvent.DurationSelected(KeepMessagesDuration.Custom(14)))
  }

  @Test
  fun `custom duration row title is italicized as a Collie setting`() {
    setContent(KeepMessagesSettingsState(allowCustomDuration = true))

    val customTitle = composeTestRule.onNodeWithText("Custom duration")
      .fetchSemanticsNode().config[SemanticsProperties.Text].single()
    assertThat(customTitle.spanStyles.any { it.start == 0 && it.end == customTitle.length && it.item.fontStyle == FontStyle.Italic }).isTrue()
  }

  private fun setContent(state: KeepMessagesSettingsState) {
    composeTestRule.setContent {
      KeepMessagesSettingsScreen(
        state = state,
        onEvent = { events += it }
      )
    }
  }
}
