/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messagedetails

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.CoreUiDependenciesRule
import org.signal.core.ui.compose.theme.SignalTheme
import org.thoughtcrime.securesms.database.model.MessageSourceKind
import org.thoughtcrime.securesms.messagedetails.InternalMessageDetailsViewModel.ViewState

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class InternalMessageDetailsFragmentTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @get:Rule
  val coreUiDependenciesRule = CoreUiDependenciesRule(ApplicationProvider.getApplicationContext())

  @Test
  fun verifiedLinkedDeviceDisplaysFormattedValueAndCopiesRawId() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    composeTestRule.setContent {
      SignalTheme {
        Content(
          state = ViewState(
            id = 42L,
            sentTimestamp = 1_000L,
            receivedTimestamp = 2_000L,
            serverSentTimestamp = 1_500L,
            from = RecipientId.from(2),
            to = RecipientId.from(1),
            sourceKind = MessageSourceKind.SYNCED_SENT_TRANSCRIPT,
            sourceDeviceId = 7,
            attachments = emptyList()
          )
        )
      }
    }

    composeTestRule.onNodeWithText("Sending device ID: Linked device (7)").assertIsDisplayed().performClick()
    assertThat(clipboard.primaryClip!!.getItemAt(0).text.toString()).isEqualTo("7")

    composeTestRule.onNodeWithText("Source kind: SYNCED_SENT_TRANSCRIPT").assertIsDisplayed().performClick()
    assertThat(clipboard.primaryClip!!.getItemAt(0).text.toString()).isEqualTo("SYNCED_SENT_TRANSCRIPT")
  }

  @Test
  fun unknownSourceDisplaysNotAvailableEvenIfDeviceIdWasNonNull() {
    composeTestRule.setContent {
      SignalTheme {
        Content(
          state = ViewState(
            id = 43L,
            sentTimestamp = 1_000L,
            receivedTimestamp = 2_000L,
            serverSentTimestamp = 1_500L,
            from = RecipientId.from(2),
            to = RecipientId.from(1),
            sourceKind = MessageSourceKind.UNKNOWN,
            sourceDeviceId = 3,
            attachments = emptyList()
          )
        )
      }
    }

    composeTestRule.onNodeWithText("Sending device ID: N/A").assertIsDisplayed()
    composeTestRule.onNodeWithText("Source kind: UNKNOWN").assertIsDisplayed()
  }
}
