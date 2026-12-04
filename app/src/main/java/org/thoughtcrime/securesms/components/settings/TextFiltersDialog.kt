/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import org.thoughtcrime.securesms.R

@Composable
internal fun TextFiltersDialog(initialRules: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
  var rules by rememberSaveable { mutableStateOf(initialRules) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.TextFiltersDialog__title)) },
    text = {
      Column {
        Text(stringResource(R.string.TextFiltersDialog__description))
        OutlinedTextField(
          value = rules,
          onValueChange = { rules = it },
          label = { Text(stringResource(R.string.TextFiltersDialog__rules)) },
          minLines = 4,
          maxLines = 8,
          modifier = Modifier.fillMaxWidth()
        )
      }
    },
    confirmButton = {
      TextButton(onClick = { onSave(rules) }) { Text(stringResource(android.R.string.ok)) }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
    }
  )
}
