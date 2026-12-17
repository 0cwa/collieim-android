/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.core.models.storage

import java.util.concurrent.TimeUnit

/** How long messages are kept before they are automatically deleted. */
sealed class KeepMessagesDuration(val duration: Long) {
  /** Identifies this duration among presets and custom day counts. Never -1, which means "not recorded". */
  abstract val trimId: Int

  class Preset internal constructor(val id: Int, duration: Long, val name: String) : KeepMessagesDuration(duration) {
    override val trimId: Int = id

    override fun toString(): String = name
  }

  data class Custom(val days: Int) : KeepMessagesDuration(TimeUnit.DAYS.toMillis(days.toLong())) {
    init {
      require(days > 0) { "Retention days must be positive." }
    }

    override val trimId: Int = -1 - days
  }

  companion object {
    @JvmField val FOREVER = Preset(0, Long.MAX_VALUE, "FOREVER")
    @JvmField val ONE_YEAR = Preset(1, TimeUnit.DAYS.toMillis(367), "ONE_YEAR")
    @JvmField val SIX_MONTHS = Preset(2, TimeUnit.DAYS.toMillis(183), "SIX_MONTHS")
    @JvmField val THIRTY_DAYS = Preset(3, TimeUnit.DAYS.toMillis(30), "THIRTY_DAYS")

    val entries: List<Preset> = listOf(FOREVER, ONE_YEAR, SIX_MONTHS, THIRTY_DAYS)

    @JvmStatic
    fun fromId(id: Int): Preset = entries.getOrNull(id) ?: FOREVER
  }
}
