/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.audio

import android.media.AudioManager
import android.media.AudioManager.OnAudioFocusChangeListener

/** Owns one recording's focus listener and only accepts losses while that session is active. */
internal fun interface AudioFocusLossCallback {
  fun onAudioFocusLoss(session: AudioRecorderFocusSession)
}

internal class AudioRecorderFocusSession(
  private val shouldRequestAudioFocus: Boolean,
  private val request: (OnAudioFocusChangeListener) -> Int,
  private val abandon: () -> Int,
  private val onAudioFocusLoss: AudioFocusLossCallback
) {
  @Volatile private var active = false
  private var requestAttempted = false

  private val focusChangeListener = OnAudioFocusChangeListener { focusChange ->
    if (active && focusChange == AudioManager.AUDIOFOCUS_LOSS) {
      onAudioFocusLoss.onAudioFocusLoss(this)
    }
  }

  fun requestAudioFocus(): Int? {
    if (!shouldRequestAudioFocus) return null
    active = true
    requestAttempted = true
    return request(focusChangeListener)
  }

  fun abandonAudioFocus() {
    active = false
    if (requestAttempted) {
      requestAttempted = false
      abandon()
    }
  }
}
