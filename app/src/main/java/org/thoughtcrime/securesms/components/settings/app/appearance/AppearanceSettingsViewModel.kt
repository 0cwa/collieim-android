/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.appearance

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import org.signal.appsettings.appearance.AppearanceSettingsAction
import org.signal.appsettings.appearance.AppearanceSettingsEvent
import org.signal.appsettings.appearance.AppearanceSettingsState
import org.signal.appsettings.routes.AppSettingsNavigationEvent
import org.signal.appsettings.routes.AppSettingsRoute
import org.signal.appsettings.routes.navigateBack
import org.signal.appsettings.routes.navigateTo
import org.signal.core.ui.compose.EventDrivenViewModel
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.flags.CollieFlags
import org.signal.core.ui.compose.theme.CustomThemeColor
import org.thoughtcrime.securesms.util.ThemePalettes

/**
 * Drives [org.signal.appsettings.appearance.AppearanceSettingsScreen]. Navigation goes straight to [parentEventEmitter].
 */
class AppearanceSettingsViewModel(
  private val parentEventEmitter: (AppSettingsNavigationEvent) -> Unit
) : EventDrivenViewModel<AppearanceSettingsEvent>(TAG) {

  companion object {
    private val TAG = Log.tag(AppearanceSettingsViewModel::class)
  }

  private val _state = MutableStateFlow(readState())
  private val _actions = Channel<AppearanceSettingsAction>(Channel.BUFFERED)

  val state: StateFlow<AppearanceSettingsState> = _state.asStateFlow()
  val actions: Flow<AppearanceSettingsAction> = _actions.receiveAsFlow()

  override suspend fun processEvent(event: AppearanceSettingsEvent) {
    val currentState = _state.value
    when (event) {
      AppearanceSettingsEvent.NavigateBackClicked -> parentEventEmitter.navigateBack()

      is AppearanceSettingsEvent.LanguageSelected -> {
        _state.update { it.copy(dialog = AppearanceSettingsState.Dialog.ConfirmLanguageChange(event.language)) }
      }

      AppearanceSettingsEvent.LanguageChangeConfirmed -> {
        val dialog = _state.value.dialog as? AppearanceSettingsState.Dialog.ConfirmLanguageChange ?: return
        _state.update { it.copy(language = dialog.language, dialog = AppearanceSettingsState.Dialog.None) }
        AppearanceSettingsRepository.applyLanguage(dialog.language)
      }

      is AppearanceSettingsEvent.ThemeSelected -> {
        AppearanceSettingsRepository.setAppearance(event.theme, currentState.dynamicColors)
        _state.update { it.copy(theme = event.theme) }
        _actions.send(AppearanceSettingsAction.ApplySplashScreenTheme(event.theme, currentState.dynamicColors))
      }

      is AppearanceSettingsEvent.DynamicColorsChanged -> {
        if (currentState.userThemingEnabled) return
        AppearanceSettingsRepository.setAppearance(currentState.theme, event.enabled)
        _state.update { it.copy(dynamicColors = event.enabled) }
        _actions.send(AppearanceSettingsAction.ApplySplashScreenTheme(currentState.theme, event.enabled))
      }

      is AppearanceSettingsEvent.PaletteSelected -> {
        val validCustom = currentState.customColorEnabled && currentState.isDynamicColorsAvailable && CustomThemeColor.fromSelection(event.palette) != null
        if (!currentState.userThemingEnabled || event.palette == currentState.palette ||
          (event.palette !in currentState.availablePalettes && !validCustom)
        ) return
        val dynamicColors = event.palette == ThemePalettes.SYSTEM
        AppearanceSettingsRepository.setPalette(event.palette)
        _state.update { it.copy(palette = event.palette, dynamicColors = dynamicColors) }
        _actions.send(AppearanceSettingsAction.ApplySplashScreenTheme(currentState.theme, dynamicColors))
      }

      is AppearanceSettingsEvent.PureBlackChanged -> {
        if (!currentState.userThemingEnabled || event.enabled == currentState.pureBlack) return
        AppearanceSettingsRepository.setPureBlack(event.enabled)
        _state.update { it.copy(pureBlack = event.enabled) }
      }

      AppearanceSettingsEvent.ChatColorAndWallpaperClicked -> parentEventEmitter.navigateTo(AppSettingsRoute.AppearanceRoute.Wallpaper)

      AppearanceSettingsEvent.AppIconClicked -> parentEventEmitter.navigateTo(AppSettingsRoute.AppearanceRoute.AppIconSelection)

      is AppearanceSettingsEvent.MessageFontSizeSelected -> {
        AppearanceSettingsRepository.setMessageFontSize(event.size)
        _state.update { it.copy(messageFontSize = event.size) }
      }

      AppearanceSettingsEvent.NavigationBarSizeClicked -> {
        _state.update { it.copy(dialog = AppearanceSettingsState.Dialog.NavigationBarSize(isCompact = it.isCompactNavigationBar)) }
      }

      is AppearanceSettingsEvent.NavigationBarSizeSelected -> {
        val dialog = _state.value.dialog as? AppearanceSettingsState.Dialog.NavigationBarSize ?: return
        _state.update { it.copy(dialog = dialog.copy(isCompact = event.isCompact)) }
      }

      AppearanceSettingsEvent.NavigationBarSizeConfirmed -> {
        val dialog = _state.value.dialog as? AppearanceSettingsState.Dialog.NavigationBarSize ?: return
        AppearanceSettingsRepository.setCompactNavigationBar(dialog.isCompact)
        _state.update { it.copy(isCompactNavigationBar = dialog.isCompact, dialog = AppearanceSettingsState.Dialog.None) }
      }

      AppearanceSettingsEvent.DialogDismissed -> _state.update { it.copy(dialog = AppearanceSettingsState.Dialog.None) }
    }
  }

  private fun readState(): AppearanceSettingsState {
    return AppearanceSettingsState(
      language = AppearanceSettingsRepository.getLanguage(),
      theme = AppearanceSettingsRepository.getTheme(),
      dynamicColors = AppearanceSettingsRepository.isDynamicColorsEnabled(),
      isDynamicColorsAvailable = AppearanceSettingsRepository.isDynamicColorsAvailable(),
      userThemingEnabled = CollieFlags.userTheming,
      customColorEnabled = CollieFlags.customAppearanceColor,
      palette = if (CollieFlags.userTheming) AppearanceSettingsRepository.getPalette() else ThemePalettes.COLLIE,
      availablePalettes = if (CollieFlags.userTheming) AppearanceSettingsRepository.getAvailablePalettes() else emptyList(),
      pureBlack = CollieFlags.userTheming && AppearanceSettingsRepository.isPureBlackEnabled(),
      messageFontSize = AppearanceSettingsRepository.getMessageFontSize(),
      isCompactNavigationBar = AppearanceSettingsRepository.isCompactNavigationBar(),
      isSystemThemeAvailable = AppearanceSettingsRepository.isSystemThemeAvailable(),
      isAppIconSupported = AppearanceSettingsRepository.isAppIconSupported()
    )
  }
}
