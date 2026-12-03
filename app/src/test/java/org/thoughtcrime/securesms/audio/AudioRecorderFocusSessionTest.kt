/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.audio

import android.app.Application
import android.media.AudioManager
import android.media.AudioManager.OnAudioFocusChangeListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class AudioRecorderFocusSessionTest {
  @Test
  fun `default behavior requests and abandons focus once`() {
    val calls = mutableListOf<String>()
    val session = AudioRecorderFocusSession(
      shouldRequestAudioFocus = true,
      request = { calls += "request"; 1 },
      abandon = { calls += "abandon"; 1 },
      onAudioFocusLoss = {}
    )

    assertEquals(1, session.requestAudioFocus())
    session.abandonAudioFocus()
    session.abandonAudioFocus()

    assertEquals(listOf("request", "abandon"), calls)
  }

  @Test
  fun `opt in skips both focus request and release`() {
    val calls = mutableListOf<String>()
    val session = AudioRecorderFocusSession(
      shouldRequestAudioFocus = false,
      request = { calls += "request"; 1 },
      abandon = { calls += "abandon"; 1 },
      onAudioFocusLoss = {}
    )

    assertNull(session.requestAudioFocus())
    session.abandonAudioFocus()

    assertEquals(emptyList<String>(), calls)
  }

  @Test
  fun `a previous session focus loss does not reach the current session`() {
    val listeners = mutableListOf<OnAudioFocusChangeListener>()
    val deliveredLosses = mutableListOf<AudioRecorderFocusSession>()
    var currentSession: AudioRecorderFocusSession? = null

    fun newSession(): AudioRecorderFocusSession = AudioRecorderFocusSession(
      shouldRequestAudioFocus = true,
      request = { listener -> listeners += listener; 1 },
      abandon = { 1 },
      onAudioFocusLoss = { session ->
        if (session === currentSession) deliveredLosses += session
      }
    )

    val previousSession = newSession()
    currentSession = previousSession
    previousSession.requestAudioFocus()
    previousSession.abandonAudioFocus()

    val current = newSession()
    currentSession = current
    current.requestAudioFocus()

    listeners[0].onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
    assertEquals(emptyList<AudioRecorderFocusSession>(), deliveredLosses)

    listeners[1].onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
    assertEquals(listOf(current), deliveredLosses)
  }

  @Test
  fun `resume accepts focus loss only from the renewed request`() {
    val listeners = mutableListOf<OnAudioFocusChangeListener>()
    var losses = 0
    var releases = 0
    val session = AudioRecorderFocusSession(
      shouldRequestAudioFocus = true,
      request = { listeners += it; AudioManager.AUDIOFOCUS_REQUEST_GRANTED },
      abandon = { releases++; AudioManager.AUDIOFOCUS_REQUEST_GRANTED },
      onAudioFocusLoss = { losses++ }
    )

    session.requestAudioFocus()
    session.abandonAudioFocus()
    session.requestAudioFocus()
    listeners.first().onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
    assertEquals(0, losses)
    listeners.last().onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
    assertEquals(1, losses)
    session.abandonAudioFocus()
    assertEquals(2, releases)
  }
}
