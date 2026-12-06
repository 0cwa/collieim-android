/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.conversation.shared

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import org.signal.appsettings.asCollieSettingTitle
import org.signal.core.ui.compose.Rows
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.components.settings.TextFiltersDialog
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.keyvalue.SignalStore

@Composable
internal fun ChatTextFiltersRow(recipientId: Long) {
  if (!CollieFlags.textFilters) return
  var editing by rememberSaveable(recipientId) { mutableStateOf(false) }

  Rows.TextRow(
    text = stringResource(R.string.TextFiltersDialog__title).asCollieSettingTitle(),
    onClick = { editing = true }
  )

  if (editing) {
    TextFiltersDialog(
      initialRules = SignalStore.settings.getChatTextFilters(recipientId),
      onSave = {
        SignalStore.settings.setChatTextFilters(recipientId, it)
        editing = false
      },
      onDismiss = { editing = false }
    )
  }
}
