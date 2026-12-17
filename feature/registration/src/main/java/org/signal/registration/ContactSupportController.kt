/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.registration

import android.content.Context

/**
 * Controller to let users open the local debug log or Collie support during registration.
 */
interface ContactSupportController {

  fun openDebugLog(context: Context)

  fun openCollieSupport(context: Context)
}
