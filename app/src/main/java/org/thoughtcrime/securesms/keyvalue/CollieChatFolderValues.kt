/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.keyvalue

import org.signal.storage.keyvalue.KeyValueStore
import org.signal.storage.keyvalue.SignalStoreValues
import org.signal.storage.keyvalue.stringValue

/**
 * Smart chat tab rules for this phone. Not synced through Storage Service, not in backups and not transferred:
 * stock Signal clients would drop them, so they stay with the device that set them.
 */
class CollieChatFolderValues(store: KeyValueStore) : SignalStoreValues(store) {

  companion object {
    internal const val OVERLAY = "collie.chat_folders.overlay.v1"
  }

  override fun onFirstEverAppLaunch() = Unit

  override val keysToIncludeInBackup: List<String> = emptyList()

  /** JSON written by `CollieChatFolderRulesStore`, or null before anything was set. */
  var overlayJson: String? by stringValue(OVERLAY, null)
}
