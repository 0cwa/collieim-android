/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.conversation.shared

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.font.FontStyle
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
class ChatTextFiltersRowTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @get:Rule
  val coreUiDependenciesRule = CoreUiDependenciesRule(ApplicationProvider.getApplicationContext())

  private val app: Application
    get() = ApplicationProvider.getApplicationContext()

  @Test
  fun `row renders italicized title, plain scope subtitle, and Off when no rules are configured`() {
    composeTestRule.setContent {
      SignalTheme {
        ChatTextFiltersRowContent(
          stateKey = 1L,
          initialRules = "  \n\n  ",
          onSaveRules = {}
        )
      }
    }

    val title = app.getString(R.string.TextFiltersDialog__title)
    val description = app.getString(R.string.ChatTextFiltersRow__description)
    val off = app.getString(R.string.ChatTextFiltersRow__off)

    composeTestRule.onNodeWithTag(ChatTextFiltersRowTestTags.ROW).assertIsDisplayed()
    composeTestRule.onNodeWithText(title).assertIsDisplayed()
    composeTestRule.onNodeWithText(description).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ChatTextFiltersRowTestTags.STATUS, useUnmergedTree = true)
      .assertIsDisplayed()
      .assertTextEquals(off)

    val texts = composeTestRule
      .onNodeWithTag(ChatTextFiltersRowTestTags.ROW)
      .fetchSemanticsNode()
      .config[SemanticsProperties.Text]

    val titleAnnotated = texts.first { it.text == title }
    val descriptionAnnotated = texts.first { it.text == description }
    val statusAnnotated = texts.first { it.text == off }

    assertTrue(titleAnnotated.spanStyles.any { it.item.fontStyle == FontStyle.Italic })
    assertFalse(descriptionAnnotated.spanStyles.any { it.item.fontStyle == FontStyle.Italic })
    assertFalse(statusAnnotated.spanStyles.any { it.item.fontStyle == FontStyle.Italic })
  }

  @Test
  fun `saving rules in dialog immediately updates trailing count and invokes callback`() {
    val saved = mutableListOf<String>()
    composeTestRule.setContent {
      SignalTheme {
        ChatTextFiltersRowContent(
          stateKey = 42L,
          initialRules = "",
          onSaveRules = { saved += it }
        )
      }
    }

    composeTestRule.onNodeWithTag(ChatTextFiltersRowTestTags.STATUS, useUnmergedTree = true)
      .assertTextEquals("Off")

    composeTestRule.onNodeWithTag(ChatTextFiltersRowTestTags.ROW).performClick()
    composeTestRule.onNodeWithText(app.getString(R.string.TextFiltersDialog__rules))
      .performTextReplacement("spoiler\n  \nmatch result\nspoiler")
    composeTestRule.onNodeWithText(app.getString(android.R.string.ok)).performClick()

    assertEquals(listOf("spoiler\n  \nmatch result\nspoiler"), saved)
    composeTestRule.onNodeWithTag(ChatTextFiltersRowTestTags.STATUS, useUnmergedTree = true)
      .assertTextEquals("2 filters")

    composeTestRule.onNodeWithTag(ChatTextFiltersRowTestTags.ROW).performClick()
    composeTestRule.onNodeWithText(app.getString(R.string.TextFiltersDialog__rules))
      .performTextReplacement("single")
    composeTestRule.onNodeWithText(app.getString(android.R.string.ok)).performClick()

    composeTestRule.onNodeWithTag(ChatTextFiltersRowTestTags.STATUS, useUnmergedTree = true)
      .assertTextEquals("1 filter")

    composeTestRule.onNodeWithTag(ChatTextFiltersRowTestTags.ROW).performClick()
    composeTestRule.onNodeWithText(app.getString(R.string.TextFiltersDialog__rules))
      .performTextReplacement("   ")
    composeTestRule.onNodeWithText(app.getString(android.R.string.ok)).performClick()

    composeTestRule.onNodeWithTag(ChatTextFiltersRowTestTags.STATUS, useUnmergedTree = true)
      .assertTextEquals("Off")
  }

  @Test
  fun `dismissing dialog leaves active rule count unchanged`() {
    var saveCalls = 0
    composeTestRule.setContent {
      SignalTheme {
        ChatTextFiltersRowContent(
          stateKey = 7L,
          initialRules = "spoiler",
          onSaveRules = { saveCalls++ }
        )
      }
    }

    composeTestRule.onNodeWithTag(ChatTextFiltersRowTestTags.STATUS, useUnmergedTree = true)
      .assertTextEquals("1 filter")

    composeTestRule.onNodeWithTag(ChatTextFiltersRowTestTags.ROW).performClick()
    composeTestRule.onNodeWithText(app.getString(R.string.TextFiltersDialog__rules))
      .performTextReplacement("a\nb\nc")
    composeTestRule.onNodeWithText(app.getString(android.R.string.cancel)).performClick()

    assertEquals(0, saveCalls)
    composeTestRule.onNodeWithTag(ChatTextFiltersRowTestTags.STATUS, useUnmergedTree = true)
      .assertTextEquals("1 filter")
  }

  @Test
  fun `switching stateKey resets displayed rules and closes an open dialog`() {
    var activeKey by mutableStateOf(1L)

    composeTestRule.setContent {
      SignalTheme {
        ChatTextFiltersRowContent(
          stateKey = activeKey,
          initialRules = "",
          onSaveRules = {}
        )
      }
    }

    composeTestRule.onNodeWithTag(ChatTextFiltersRowTestTags.ROW).performClick()
    composeTestRule.onNodeWithText(app.getString(R.string.TextFiltersDialog__rules))
      .performTextReplacement("spoiler")
    composeTestRule.onNodeWithText(app.getString(android.R.string.ok)).performClick()

    composeTestRule.onNodeWithTag(ChatTextFiltersRowTestTags.STATUS, useUnmergedTree = true)
      .assertTextEquals("1 filter")

    composeTestRule.onNodeWithTag(ChatTextFiltersRowTestTags.ROW).performClick()
    composeTestRule.onNodeWithText(app.getString(R.string.TextFiltersDialog__rules)).assertIsDisplayed()

    composeTestRule.runOnIdle {
      activeKey = 2L
    }

    composeTestRule.onNodeWithTag(ChatTextFiltersRowTestTags.STATUS, useUnmergedTree = true)
      .assertTextEquals("Off")
    composeTestRule.onNodeWithText(app.getString(R.string.TextFiltersDialog__rules)).assertDoesNotExist()
  }
}
