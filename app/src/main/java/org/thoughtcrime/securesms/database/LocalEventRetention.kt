/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import org.thoughtcrime.securesms.flags.CollieFlags
import java.util.concurrent.TimeUnit

/** Calculates the local lifetime of display notices without changing their message payload. */
internal object LocalEventRetention {
  fun deadline(
    type: Long,
    announcedTimerMillis: Long,
    previousTimerSeconds: Long,
    createdAt: Long,
    expireTimerNotices: Boolean = false,
    groupTimerMillis: Long? = null,
    mixedGroupUpdate: Boolean = false
  ): Long {
    if (!CollieFlags.eventRetention) return 0L
    val timerNotice = MessageTypes.isExpirationTimerUpdate(type) || groupTimerMillis != null
    if (timerNotice && (!expireTimerNotices || mixedGroupUpdate)) return 0
    val timerMillis = groupTimerMillis ?: announcedTimerMillis
    val lifetime = when {
      timerNotice && timerMillis > 0 -> timerMillis
      timerNotice || MessageTypes.isGroupUpdate(type) -> TimeUnit.SECONDS.toMillis(previousTimerSeconds)
      else -> 0L
    }

    return if (lifetime > 0 && createdAt in 1..Long.MAX_VALUE - lifetime) createdAt + lifetime else 0
  }
}
