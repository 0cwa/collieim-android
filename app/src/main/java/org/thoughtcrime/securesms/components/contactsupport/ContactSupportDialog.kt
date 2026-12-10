/*
 * Copyright 2025 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.contactsupport

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.Dialogs
import org.signal.core.ui.compose.Previews
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.logsubmit.CollieDebugLogSupport

interface ContactSupportCallbacks {
  fun openDebugLog()
  fun openCollieSupport()
  fun cancel()

  object Empty : ContactSupportCallbacks {
    override fun openDebugLog() = Unit
    override fun openCollieSupport() = Unit
    override fun cancel() = Unit
  }
}

/**
 * Local-first debug log and Collie support dialog.
 */
@Composable
fun ContactSupportDialog(
  callbacks: ContactSupportCallbacks
) {
  Dialogs.AdvancedAlertDialog(
    title = stringResource(R.string.CollieDebugLog__contact_support_title),
    body = stringResource(R.string.CollieDebugLog__contact_support_body),
    positive = stringResource(R.string.CollieDebugLog__open_debug_log),
    onPositive = { callbacks.openDebugLog() },
    neutral = stringResource(R.string.CollieDebugLog__open_support),
    onNeutral = { callbacks.openCollieSupport() },
    negative = stringResource(R.string.CollieDebugLog__no_thanks),
    onNegative = { callbacks.cancel() }
  )
}

/**
 * Handles the selected local-first debug log or Collie support action from [ContactSupportDialog].
 */
@Composable
fun <Reason> ContactSupportActionEffect(
  contactSupportState: ContactSupportViewModel.ContactSupportState<Reason>,
  hide: () -> Unit
) {
  val context = LocalContext.current
  LaunchedEffect(contactSupportState.pendingAction) {
    when (contactSupportState.pendingAction) {
      ContactSupportViewModel.ContactSupportAction.OPEN_DEBUG_LOG -> {
        CollieDebugLogSupport.openDebugLogActivity(context)
        hide()
      }

      ContactSupportViewModel.ContactSupportAction.OPEN_SUPPORT -> {
        if (!CollieDebugLogSupport.openCollieSupport(context)) {
          Toast.makeText(context, R.string.CollieDebugLog__error_no_browser, Toast.LENGTH_SHORT).show()
        }
        hide()
      }

      null -> Unit
    }
  }
}

@DayNightPreviews
@Composable
private fun ContactSupportDialogPreview() {
  Previews.Preview {
    ContactSupportDialog(
      callbacks = ContactSupportCallbacks.Empty
    )
  }
}
