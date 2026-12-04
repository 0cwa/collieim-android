/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.collie

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.signal.appsettings.collie.UsbLockSettingsScreen
import org.signal.appsettings.routes.AppSettingsNavigationEvent
import org.signal.appsettings.routes.navigateBack
import org.signal.storage.keyvalue.PlainTextKeyValueStore
import org.thoughtcrime.securesms.keyvalue.SignalStore

@Composable
fun UsbLockSettingsEntry(parentEventEmitter: (AppSettingsNavigationEvent) -> Unit) {
  var selectedModes by remember { mutableIntStateOf(SignalStore.molly.usbLockModes) }
  UsbLockSettingsScreen(
    selectedModes = selectedModes,
    passphraseConfigured = PlainTextKeyValueStore.passphraseLockEnabled,
    onModeChanged = { mode, selected ->
      val updatedModes = if (selected) selectedModes or mode.mask else selectedModes and mode.mask.inv()
      SignalStore.molly.usbLockModes = updatedModes
      selectedModes = updatedModes
    },
    onBack = { parentEventEmitter.navigateBack() }
  )
}
