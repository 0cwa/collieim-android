/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.audio

import android.media.AudioManager
import android.media.AudioManager.OnAudioFocusChangeListener

/** Owns one recording's focus listener and only accepts losses while that session is active. */
internal fun interface AudioFocusLossCallback {
  fun onAudioFocusLoss(session: AudioRecorderFocusSession, requestToken: Any)
}

internal class AudioRecorderFocusSession(
  private val shouldRequestAudioFocus: Boolean,
  private val request: (OnAudioFocusChangeListener) -> Int,
  private val abandon: () -> Int,
  private val onAudioFocusLoss: AudioFocusLossCallback
) {
  @Volatile private var activeRequest: Any? = null

  fun ownsRequest(requestToken: Any): Boolean = activeRequest === requestToken

  fun requestAudioFocus(): Int? {
    if (!shouldRequestAudioFocus) return null
    val token = Any()
    activeRequest = token
    return request { focusChange ->
      if (activeRequest === token && focusChange == AudioManager.AUDIOFOCUS_LOSS) {
        onAudioFocusLoss.onAudioFocusLoss(this, token)
      }
    }
  }

  fun abandonAudioFocus() {
    if (activeRequest != null) {
      activeRequest = null
      abandon()
    }
  }
}
