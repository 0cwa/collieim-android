/*
 * Copyright 2026 0cwa
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.translation

import android.content.Context
import org.thoughtcrime.securesms.BuildConfig
import org.signal.core.models.recipients.RecipientId

/** Only an explicitly selected route for this exact provider approval is an opt-in. */
internal class InlineTranslationPreferences(context: Context, recipientId: RecipientId) {
  val preferences = context.applicationContext.getSharedPreferences("inline_translation", Context.MODE_PRIVATE)
  val key = recipientId.serialize()

  fun read(): TranslationDirection? {
    val parts = preferences.getString(key, null)?.split('|') ?: return null
    if (parts.firstOrNull() != BuildConfig.COLLIEGLOT_APK_SHA256) return null
    return when {
      parts.size == 3 -> TranslationDirection(parts[1], parts[2])
      parts.size == 4 && parts[3] == VIA_ENGLISH -> TranslationDirection(parts[1], parts[2], TranslationMode.VIA_ENGLISH)
      else -> null
    }
  }

  fun write(direction: TranslationDirection?) {
    val editor = preferences.edit()
    if (direction == null) {
      editor.remove(key)
    } else {
      val direct = "${BuildConfig.COLLIEGLOT_APK_SHA256}|${direction.source}|${direction.target}"
      editor.putString(key, if (direction.mode == TranslationMode.VIA_ENGLISH) "$direct|$VIA_ENGLISH" else direct)
    }
    editor.apply()
  }

  private companion object {
    const val VIA_ENGLISH = "via-english"
  }
}
