/*
 * Copyright 2025 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.contactsupport

import android.content.Intent
import org.thoughtcrime.securesms.logsubmit.SubmitDebugLogActivity
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.Dialogs
import org.signal.core.ui.compose.Previews
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.util.CommunicationActions
import org.thoughtcrime.securesms.util.SupportEmailUtil

interface ContactSupportCallbacks {
  fun submitWithoutDebuglog()
  fun cancel()

  object Empty : ContactSupportCallbacks {
    override fun submitWithoutDebuglog() = Unit
    override fun cancel() = Unit
  }

  fun interface StringForReason<Reason> {
    @StringRes
    operator fun invoke(reason: Reason?): Int
  }
}

/**
 * Three-option contact support dialog.
 */
@Composable
fun ContactSupportDialog(
  showInProgress: Boolean,
  callbacks: ContactSupportCallbacks
) {
  val context = LocalContext.current
  if (showInProgress) {
    Dialogs.IndeterminateProgressDialog()
  } else {
    Dialogs.AdvancedAlertDialog(
      title = stringResource(R.string.collie_debug_log_support_title),
      body = stringResource(R.string.collie_debug_log_support_body),
      positive = stringResource(R.string.collie_debug_log_open),
      onPositive = { callbacks.cancel(); context.startActivity(Intent(context, SubmitDebugLogActivity::class.java)) },
      neutral = stringResource(R.string.collie_debug_log_contact),
      onNeutral = { callbacks.submitWithoutDebuglog() },
      negative = stringResource(android.R.string.cancel),
      onNegative = { callbacks.cancel() }
    )
  }
}

/**
 * Used in conjunction with [ContactSupportDialog] and [ContactSupportViewModel] to trigger
 * sending an email when ready.
 */
@Composable
fun <Reason> SendSupportEmailEffect(
  contactSupportState: ContactSupportViewModel.ContactSupportState<Reason>,
  subjectRes: ContactSupportCallbacks.StringForReason<Reason>,
  filterRes: ContactSupportCallbacks.StringForReason<Reason>,
  hide: () -> Unit
) {
  val subject = stringResource(subjectRes(contactSupportState.reason))
  val helpDebugLog = stringResource(R.string.HelpFragment__debug_log)

  val context = LocalContext.current
  LaunchedEffect(contactSupportState.sendEmail) {
    if (contactSupportState.sendEmail) {
      val prefix = if (contactSupportState.debugLogUrl != null) {
        "\n$helpDebugLog ${contactSupportState.debugLogUrl}\n\n"
      } else {
        ""
      }

      val body = SupportEmailUtil.generateSupportEmailBody(context, filterRes(contactSupportState.reason), prefix, null)
      CommunicationActions.openEmail(context, SupportEmailUtil.getSupportEmailAddress(context), subject, body)
      hide()
    }
  }
}

@DayNightPreviews
@Composable
private fun ContactSupportDialogPreview() {
  Previews.Preview {
    ContactSupportDialog(
      false,
      ContactSupportCallbacks.Empty
    )
  }
}
