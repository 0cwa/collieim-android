/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.keyvalue

import org.signal.storage.keyvalue.KeyValueStore
import org.signal.storage.keyvalue.SignalStoreValues

/** Device-local preferences for voice note recording. */
class VoiceNoteRecordingValues(store: KeyValueStore) : SignalStoreValues(store) {
  private companion object {
    const val KEEP_MUSIC_PLAYING_WHILE_RECORDING = "voice_note_recording.keep_music_playing"
  }

  override fun onFirstEverAppLaunch() = Unit
  override val keysToIncludeInBackup: List<String> = emptyList()

  var keepMusicPlayingWhileRecording: Boolean
    get() = getBoolean(KEEP_MUSIC_PLAYING_WHILE_RECORDING, false)
    set(value) = putBoolean(KEEP_MUSIC_PLAYING_WHILE_RECORDING, value)

  /** The existing exclusive focus behavior remains the default. */
  val shouldRequestAudioFocus: Boolean
    get() = !keepMusicPlayingWhileRecording
}
