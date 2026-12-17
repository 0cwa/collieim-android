/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.appsettings.appearance

import org.junit.Test
import org.signal.core.ui.SignalLayoutStressTest
import org.signal.core.ui.compose.theme.CustomThemeColor
import org.signal.core.ui.compose.theme.UserPalettes

class AppearanceSettingsLayoutTest : SignalLayoutStressTest() {

  private val populated = AppearanceSettingsState(
    language = "pt_BR",
    theme = AppearanceSettingsState.Theme.DARK,
    messageFontSize = 28,
    isCompactNavigationBar = true
  )

  @Test
  fun `default`() = assertPassesLayoutChecks {
    AppearanceSettingsScreen(state = AppearanceSettingsState(), onEvent = {})
  }

  @Test
  fun `populated`() = assertPassesLayoutChecks {
    AppearanceSettingsScreen(state = populated, onEvent = {})
  }

  @Test
  fun `without system theme or app icon`() = assertPassesLayoutChecks {
    AppearanceSettingsScreen(state = populated.copy(isSystemThemeAvailable = false, isAppIconSupported = false), onEvent = {})
  }

  @Test
  fun `confirming a language change`() = assertPassesLayoutChecks {
    AppearanceSettingsScreen(state = populated.copy(dialog = AppearanceSettingsState.Dialog.ConfirmLanguageChange("de")), onEvent = {})
  }

  @Test
  fun `picking a navigation bar size`() = assertPassesLayoutChecks {
    AppearanceSettingsScreen(state = populated.copy(dialog = AppearanceSettingsState.Dialog.NavigationBarSize(isCompact = true)), onEvent = {})
  }

  @Test
  fun `palette picker with system note and inline custom swatch`() = assertPassesLayoutChecks {
    AppearanceSettingsScreen(
      state = populated.copy(
        userThemingEnabled = true,
        customColorEnabled = true,
        isDynamicColorsAvailable = true,
        palette = UserPalettes.SYSTEM_ID,
        availablePalettes = listOf(UserPalettes.COLLIE_ID, UserPalettes.SYSTEM_ID) + UserPalettes.all.map { it.id }
      ),
      onEvent = {}
    )
  }

  @Test
  fun `custom color dialog`() = assertPassesLayoutChecks {
    CustomColorDialog(
      initialColor = CustomThemeColor.DEFAULT_PREVIEW_COLOR,
      onDismiss = {},
      onApply = {}
    )
  }
}
