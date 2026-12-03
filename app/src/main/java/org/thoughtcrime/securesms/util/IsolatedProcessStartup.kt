/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.util

import android.content.Context
import android.os.Build
import android.os.Process

/** Process identity check used before ApplicationContext initializes app-private state. */
object IsolatedProcessStartup {
  @JvmStatic
  fun isIsolatedProcess(context: Context): Boolean {
    // Android supplies the owning app's UID with the application context.
    val uidIsIsolated = Process.myUid() != context.applicationInfo.uid
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && Process.isIsolated() != uidIsIsolated) {
      throw IllegalStateException("Android isolated-process identity checks disagree")
    }

    return uidIsIsolated
  }
}
