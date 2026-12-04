/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.backup.v2.local

/** The media selection for one encrypted V2 backup. */
@JvmInline
value class BackupMediaSelection private constructor(val mask: Int) {
  enum class Category(internal val bit: Int, internal val mimePrefix: String?) {
    PHOTOS(1, "image/"),
    VIDEOS(2, "video/"),
    AUDIO(4, "audio/"),
    FILES(8, null)
  }

  operator fun contains(category: Category): Boolean = (mask and category.bit) != 0

  fun toggle(category: Category): BackupMediaSelection = BackupMediaSelection(mask xor category.bit)

  companion object {
    val ALL = BackupMediaSelection(15)

    fun fromMask(mask: Int): BackupMediaSelection {
      require(mask in 0..ALL.mask) { "Invalid backup media selection" }
      return BackupMediaSelection(mask)
    }
  }
}
