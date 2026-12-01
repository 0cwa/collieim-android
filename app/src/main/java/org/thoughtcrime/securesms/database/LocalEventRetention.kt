/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import java.util.concurrent.TimeUnit

/** Calculates the local lifetime of display notices without changing their message payload. */
internal object LocalEventRetention {
  fun deadline(type: Long, announcedTimerMillis: Long, previousTimerSeconds: Long, createdAt: Long): Long {
    val lifetime = when {
      MessageTypes.isExpirationTimerUpdate(type) && announcedTimerMillis > 0 -> announcedTimerMillis
      MessageTypes.isExpirationTimerUpdate(type) || MessageTypes.isGroupUpdate(type) -> TimeUnit.SECONDS.toMillis(previousTimerSeconds)
      else -> 0L
    }

    return if (lifetime > 0 && createdAt in 1..Long.MAX_VALUE - lifetime) createdAt + lifetime else 0
  }
}
