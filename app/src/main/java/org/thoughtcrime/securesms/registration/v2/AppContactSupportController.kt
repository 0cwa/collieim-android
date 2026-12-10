/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.registration.v2

import android.content.Context
import android.widget.Toast
import org.signal.registration.ContactSupportController
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.logsubmit.CollieDebugLogSupport

/**
 * App-side implementation of the registration module's [ContactSupportController].
 */
class AppContactSupportController : ContactSupportController {

  override fun openDebugLog(context: Context) {
    CollieDebugLogSupport.openDebugLogActivity(context)
  }

  override fun openCollieSupport(context: Context) {
    if (!CollieDebugLogSupport.openCollieSupport(context)) {
      Toast.makeText(context, R.string.CollieDebugLog__error_no_browser, Toast.LENGTH_SHORT).show()
    }
  }
}
