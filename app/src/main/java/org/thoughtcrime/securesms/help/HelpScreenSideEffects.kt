/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.help

import android.content.Context
import android.net.Uri

sealed interface HelpScreenSideEffects {
  data class OpenEmail(val subject: String, val body: String) : HelpScreenSideEffects
  data class OpenEmailWithAttachment(
    val subject: String,
    val body: String,
    val attachmentUri: Uri,
    val displayName: String
  ) : HelpScreenSideEffects
  data class ShowSnackbar(val messageRes: Int) : HelpScreenSideEffects {
    fun getMessage(context: Context): String = context.getString(messageRes)
  }
  data object ShakeCategory : HelpScreenSideEffects
}
