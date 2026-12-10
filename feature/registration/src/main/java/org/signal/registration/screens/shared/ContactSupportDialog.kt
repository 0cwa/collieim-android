/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.registration.screens.shared

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.Dialogs
import org.signal.core.ui.compose.Previews
import org.signal.registration.R
import org.signal.registration.RegistrationDependencies

/**
 * Local-first debug log and Collie support dialog. Mirrors the app-module ContactSupportDialog.
 */
@Composable
fun ContactSupportDialog(
  state: ContactSupportState,
  onEvent: (ContactSupportEvents) -> Unit
) {
  Dialogs.AdvancedAlertDialog(
    title = stringResource(R.string.CollieRegistrationDebugLog__title),
    body = stringResource(R.string.CollieRegistrationDebugLog__body),
    positive = stringResource(R.string.CollieRegistrationDebugLog__open_debug_log),
    onPositive = { onEvent(ContactSupportEvents.OpenDebugLog) },
    neutral = stringResource(R.string.CollieRegistrationDebugLog__open_collie_support),
    onNeutral = { onEvent(ContactSupportEvents.OpenCollieSupport) },
    negative = stringResource(R.string.CollieRegistrationDebugLog__no_thanks),
    onNegative = { onEvent(ContactSupportEvents.Cancel) }
  )
}

@Composable
fun ContactSupportDialog(
  @StringRes subject: Int,
  @StringRes filter: Int,
  onDismiss: () -> Unit
) {
  val controller = RegistrationDependencies.get().contactSupportController ?: throw AssertionError("Missing support controller")
  val viewModel: ContactSupportViewModel = viewModel { ContactSupportViewModel(controller) }
  val state by viewModel.state.collectAsStateWithLifecycle()

  val context = LocalContext.current

  LaunchedEffect(state.pendingAction) {
    when (state.pendingAction) {
      ContactSupportAction.OPEN_DEBUG_LOG -> {
        controller.openDebugLog(context)
        viewModel.onEvent(ContactSupportEvents.Cancel)
        onDismiss()
      }

      ContactSupportAction.OPEN_COLLIE_SUPPORT -> {
        controller.openCollieSupport(context)
        viewModel.onEvent(ContactSupportEvents.Cancel)
        onDismiss()
      }

      null -> Unit
    }
  }

  ContactSupportDialog(
    state = state,
    onEvent = { event ->
      if (event is ContactSupportEvents.Cancel) {
        viewModel.onEvent(ContactSupportEvents.Cancel)
        onDismiss()
      } else {
        viewModel.onEvent(event)
      }
    }
  )
}

@DayNightPreviews
@Composable
private fun ContactSupportDialogPreview() {
  Previews.Preview {
    ContactSupportDialog(
      state = ContactSupportState(),
      onEvent = {}
    )
  }
}
