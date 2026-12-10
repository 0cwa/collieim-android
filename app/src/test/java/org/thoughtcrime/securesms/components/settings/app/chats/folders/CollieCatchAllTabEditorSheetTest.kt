/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.chats.folders

import android.app.Application
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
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

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CollieCatchAllTabEditorSheetTest {

  @get:Rule
  val compose = createComposeRule()

  @get:Rule
  val dependencies = CoreUiDependenciesRule(ApplicationProvider.getApplicationContext())

  @Test
  fun `character count updates by grapheme, clear icon empties input, and save tracks dirty state`() {
    var closed = false
    val saved = mutableListOf<CollieCatchAllConfig>()

    compose.setContent {
      SignalTheme {
        CollieCatchAllTabEditorContent(
          initial = CollieCatchAllConfig(mode = CollieCatchAllMode.UNCATEGORIZED),
          onSave = { saved += it },
          onClose = { closed = true }
        )
      }
    }

    compose.onNodeWithTag(CollieSmartTabsTestTags.NAME_COUNT, useUnmergedTree = true).assertTextEquals("0 / 32")
    compose.onNodeWithTag(CollieSmartTabsTestTags.NAME_CLEAR, useUnmergedTree = true).assertDoesNotExist()
    compose.onNodeWithTag(CollieSmartTabsTestTags.SAVE).assertIsNotEnabled()

    compose.onNodeWithTag(CollieSmartTabsTestTags.NAME).performTextInput("Later")
    compose.onNodeWithTag(CollieSmartTabsTestTags.NAME_COUNT, useUnmergedTree = true).assertTextEquals("5 / 32")
    compose.onNodeWithTag(CollieSmartTabsTestTags.NAME_CLEAR, useUnmergedTree = true).assertIsDisplayed()
    compose.onNodeWithTag(CollieSmartTabsTestTags.SAVE).assertIsEnabled()

    compose.onNodeWithTag(CollieSmartTabsTestTags.NAME_CLEAR, useUnmergedTree = true).performClick()
    compose.onNodeWithTag(CollieSmartTabsTestTags.NAME_COUNT, useUnmergedTree = true).assertTextEquals("0 / 32")
    compose.onNodeWithTag(CollieSmartTabsTestTags.NAME_CLEAR, useUnmergedTree = true).assertDoesNotExist()
    compose.onNodeWithTag(CollieSmartTabsTestTags.SAVE).assertIsNotEnabled()

    // Family emoji counts as one grapheme cluster.
    compose.onNodeWithTag(CollieSmartTabsTestTags.NAME).performScrollTo().performTextInput("👨‍👩‍👧‍👦")
    compose.onNodeWithTag(CollieSmartTabsTestTags.NAME_COUNT, useUnmergedTree = true).assertTextEquals("1 / 32")
    compose.onNodeWithTag(CollieSmartTabsTestTags.SAVE).performScrollTo().assertIsEnabled().performClick()
    compose.waitForIdle()

    assertTrue(closed)
    assertEquals(listOf(CollieCatchAllConfig(mode = CollieCatchAllMode.UNCATEGORIZED, customName = "👨‍👩‍👧‍👦", hideWhenEmpty = true)), saved)
  }

  @Test
  fun `save failure surfaces assertive inline error without closing and editing clears it`() {
    var shouldFail = true
    var closed = false

    compose.setContent {
      SignalTheme {
        CollieCatchAllTabEditorContent(
          initial = CollieCatchAllConfig(mode = CollieCatchAllMode.UNCATEGORIZED),
          onSave = {
            if (shouldFail) {
              throw IllegalStateException("disk full")
            }
          },
          onClose = { closed = true }
        )
      }
    }

    compose.onNodeWithTag(CollieSmartTabsTestTags.NAME).performScrollTo().performTextInput("Later")
    compose.onNodeWithTag(CollieSmartTabsTestTags.SAVE).performScrollTo().performClick()
    compose.waitForIdle()

    assertFalse(closed)
    compose.onNodeWithTag(CollieSmartTabsTestTags.SAVE_ERROR)
      .performScrollTo()
      .assertIsDisplayed()
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))

    // Editing any field clears the error.
    compose.onNodeWithTag(CollieSmartTabsTestTags.HIDE_WHEN_EMPTY).performScrollTo().performClick()
    compose.onNodeWithTag(CollieSmartTabsTestTags.SAVE_ERROR).assertDoesNotExist()

    // Retrying once saving succeeds closes the editor.
    shouldFail = false
    compose.onNodeWithTag(CollieSmartTabsTestTags.SAVE).performScrollTo().performClick()
    compose.waitForIdle()
    assertTrue(closed)
  }
}
