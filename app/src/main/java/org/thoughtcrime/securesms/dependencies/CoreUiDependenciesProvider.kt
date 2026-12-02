/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.dependencies

import android.content.Context
import org.signal.core.ui.CoreUiDependencies
import org.signal.core.ui.compose.theme.CustomThemeColor
import org.thoughtcrime.securesms.ScreenLockController
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.service.KeyCachingService
import org.thoughtcrime.securesms.util.BackupUtil
import org.thoughtcrime.securesms.util.ThemePalettes

object CoreUiDependenciesProvider : CoreUiDependencies.Provider {
  override fun provideCustomThemeSeed(context: Context): Int? = CustomThemeColor.fromSelection(ThemePalettes.selectedId(context))

  override fun provideBackupBaseDirName(): String {
    return BackupUtil.getBackupBaseDirName();
  }

  override fun provideIsIncognitoKeyboardEnabled(): Boolean {
    if (KeyCachingService.isLocked()) {
      return true
    }
    return SignalStore.settings.isIncognitoKeyboardEnabled
  }

  override fun provideIsScreenSecurityEnabled(): Boolean {
    if (ScreenLockController.alwaysSetSecureFlagOnResume || KeyCachingService.isLocked()) {
      return true
    }
    return SignalStore.settings.isScreenSecurityEnabled
  }
}
