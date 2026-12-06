/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.conversation.shared

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import org.signal.appsettings.asCollieSettingTitle
import org.signal.core.ui.compose.Rows
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.keyvalue.SignalStore

@Composable
internal fun TimerNoticeRetentionRow(recipientId: Long) {
  if (!CollieFlags.eventRetention) return
  var selectedOverride by remember(recipientId) { mutableStateOf(SignalStore.settings.getExpireTimerNoticesOverride(recipientId)) }
  var editing by rememberSaveable(recipientId) { mutableStateOf(false) }
  val choices = listOf(
    null to R.string.TimerNoticeRetention__device_default,
    false to R.string.TimerNoticeRetention__keep,
    true to R.string.TimerNoticeRetention__expire
  )

  Rows.TextRow(
    text = stringResource(R.string.TimerNoticeRetention__title).asCollieSettingTitle(),
    label = AnnotatedString(stringResource(choices.first { it.first == selectedOverride }.second)),
    onClick = { editing = true }
  )

  if (editing) {
    AlertDialog(
      onDismissRequest = { editing = false },
      title = { Text(stringResource(R.string.TimerNoticeRetention__title)) },
      text = {
        Column {
          Text(stringResource(R.string.TimerNoticeRetention__description))
          choices.forEach { (value, label) ->
            Rows.RadioRow(
              text = stringResource(label),
              selected = selectedOverride == value,
              modifier = Modifier.clickable {
                SignalStore.settings.setExpireTimerNoticesOverride(recipientId, value)
                selectedOverride = value
                editing = false
              }
            )
          }
        }
      },
      confirmButton = {
        TextButton(onClick = { editing = false }) { Text(stringResource(android.R.string.cancel)) }
      }
    )
  }
}
