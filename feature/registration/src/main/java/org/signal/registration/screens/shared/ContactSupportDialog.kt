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
 * Three-option contact support dialog. Mirrors the app-module ContactSupportDialog.
 */
@Composable
fun ContactSupportDialog(
  state: ContactSupportState,
  onEvent: (ContactSupportEvents) -> Unit
) {
  if (state.showAsProgress) {
    Dialogs.IndeterminateProgressDialog()
  } else {
    Dialogs.AdvancedAlertDialog(
      title = stringResource(R.string.collie_debug_support_title),
      body = stringResource(R.string.collie_debug_support_body),
      positive = stringResource(R.string.collie_debug_support_open),
      onPositive = { onEvent(ContactSupportEvents.SubmitWithDebugLog) },
      neutral = stringResource(R.string.collie_debug_support_continue),
      onNeutral = { onEvent(ContactSupportEvents.SubmitWithoutDebugLog) },
      negative = stringResource(android.R.string.cancel),
      onNegative = { onEvent(ContactSupportEvents.Cancel) }
    )
  }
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
  val subjectString = stringResource(subject)
  val filterString = stringResource(filter)

  LaunchedEffect(state.sendEmail) {
    if (state.sendEmail) {
      controller.sendSupportEmail(context, subjectString, filterString, state.debugLogUrl)
      viewModel.onEvent(ContactSupportEvents.Cancel)
      onDismiss()
    }
  }

  ContactSupportDialog(
    state = state,
    onEvent = { event ->
      if (event is ContactSupportEvents.SubmitWithDebugLog) {
        controller.openDebugLog(context)
        viewModel.onEvent(ContactSupportEvents.Cancel)
        onDismiss()
      } else if (event is ContactSupportEvents.Cancel) {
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
