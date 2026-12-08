/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.appsettings.appearance

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.ui.compose.theme.CustomThemeColor
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CustomColorDialogTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun `initial state renders tonal preview card, focuses hex input, and shows all 8 preset dots`() {
    composeTestRule.setContent {
      CustomColorDialog(
        initialColor = 0xFF7B4D88.toInt(),
        onDismiss = {},
        onApply = {}
      )
    }

    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.CUSTOM_COLOR_HEX)
      .performScrollTo()
      .assertTextContains("#7b4d88")
      .assertIsFocused()
    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.CUSTOM_COLOR_ERROR).assertDoesNotExist()
    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.CUSTOM_COLOR_APPLY).assertIsEnabled()

    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.CUSTOM_COLOR_PREVIEW).performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.CUSTOM_COLOR_PREVIEW_HEX).performScrollTo().assertTextEquals("#7B4D88")
    composeTestRule.onNodeWithText("Preview").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("Preset colors").performScrollTo().assertIsDisplayed()

    for (seed in QUICK_PRESET_SEEDS) {
      val expectedLabel = "#${CustomThemeColor.hex(seed).uppercase(Locale.ROOT)}"
      val dot = composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.customColorPreset(seed))
      dot.performScrollTo().assertIsDisplayed()
      composeTestRule.onNodeWithContentDescription(expectedLabel).assertIsDisplayed()
      if (seed == 0xFF7B4D88.toInt()) dot.assertIsSelected() else dot.assertIsNotSelected()
    }
  }

  @Test
  fun `clicking a preset seed dot updates hex field, preview card, and selected dot`() {
    val applied = mutableListOf<Int>()
    composeTestRule.setContent {
      CustomColorDialog(
        initialColor = 0xFF7B4D88.toInt(),
        onDismiss = {},
        onApply = { applied += it }
      )
    }

    val tealSeed = 0xFF00897B.toInt()
    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.customColorPreset(tealSeed))
      .performScrollTo()
      .performClick()

    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.CUSTOM_COLOR_PREVIEW_HEX).assertTextEquals("#00897B")
    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.customColorPreset(tealSeed)).assertIsSelected()
    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.customColorPreset(0xFF7B4D88.toInt())).assertIsNotSelected()
    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.CUSTOM_COLOR_HEX)
      .performScrollTo()
      .assertTextContains("#00897b")

    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.CUSTOM_COLOR_APPLY).performClick()
    assertThat(applied).containsExactly(tealSeed)
  }

  @Test
  fun `typing invalid hex displays error, disables apply, and keeps last valid preview`() {
    val applied = mutableListOf<Int>()
    composeTestRule.setContent {
      CustomColorDialog(
        initialColor = 0xFF2C6DA8.toInt(),
        onDismiss = {},
        onApply = { applied += it }
      )
    }

    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.CUSTOM_COLOR_HEX)
      .performScrollTo()
      .performTextReplacement("#zzzzzz")

    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.CUSTOM_COLOR_ERROR)
      .performScrollTo()
      .assertIsDisplayed()
    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.CUSTOM_COLOR_HEX)
      .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.CUSTOM_COLOR_APPLY).assertIsNotEnabled()
    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.CUSTOM_COLOR_PREVIEW_HEX)
      .performScrollTo()
      .assertTextEquals("#2C6DA8")

    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.CUSTOM_COLOR_HEX)
      .performScrollTo()
      .performImeAction()
    assertThat(applied).isEmpty()
  }

  @Test
  fun `typing valid hex and pressing IME Done submits the color`() {
    val applied = mutableListOf<Int>()
    composeTestRule.setContent {
      CustomColorDialog(
        initialColor = 0xFF7B4D88.toInt(),
        onDismiss = {},
        onApply = { applied += it }
      )
    }

    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.CUSTOM_COLOR_HEX)
      .performScrollTo()
      .performTextReplacement("#a63a5a")

    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.CUSTOM_COLOR_ERROR).assertDoesNotExist()
    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.CUSTOM_COLOR_PREVIEW_HEX)
      .performScrollTo()
      .assertTextEquals("#A63A5A")
    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.CUSTOM_COLOR_APPLY).assertIsEnabled()

    composeTestRule.onNodeWithTag(AppearanceSettingsTestTags.CUSTOM_COLOR_HEX)
      .performScrollTo()
      .performImeAction()
    assertThat(applied).containsExactly(0xFFA63A5A.toInt())
  }
}
