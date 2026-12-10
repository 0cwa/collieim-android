/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.conversation.preferences

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import androidx.core.view.ViewCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.thoughtcrime.securesms.R

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ButtonStripPreferenceTest {

  private lateinit var context: ContextThemeWrapper
  private lateinit var rootView: View
  private lateinit var viewHolder: ButtonStripPreference.ViewHolder

  @Before
  fun setUp() {
    context = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Signal_DayNight)
    rootView = LayoutInflater.from(context).inflate(R.layout.conversation_settings_button_strip, null, false)
    viewHolder = ButtonStripPreference.ViewHolder(rootView)
  }

  @Test
  fun `disabling calling disables only video and audio containers with dimmed alpha and accessibility reason`() {
    viewHolder.bind(
      ButtonStripPreference.Model(
        state = ButtonStripPreference.State(
          isMessageAvailable = true,
          isVideoAvailable = true,
          isAudioAvailable = true,
          isAudioSecure = true,
          isVideoEnabled = false,
          isAudioEnabled = false,
          isCallingDisabled = true
        ),
        enabled = true
      )
    )

    val expectedReason = context.getString(R.string.CallPermissions__calling_disabled_on_device)
    val messageContainer = rootView.findViewById<View>(R.id.button_strip_message_container)
    val messageButton = rootView.findViewById<View>(R.id.message)
    val videoContainer = rootView.findViewById<View>(R.id.button_strip_video_container)
    val videoButton = rootView.findViewById<View>(R.id.start_video)
    val audioContainer = rootView.findViewById<View>(R.id.button_strip_audio_container)
    val audioButton = rootView.findViewById<View>(R.id.start_audio)

    assertTrue(messageContainer.isEnabled)
    assertTrue(messageButton.isEnabled)
    assertEquals(1.0f, messageContainer.alpha, 0.001f)

    assertFalse(videoContainer.isEnabled)
    assertFalse(videoButton.isEnabled)
    assertEquals(0.5f, videoContainer.alpha, 0.001f)
    assertEquals(expectedReason, ViewCompat.getStateDescription(videoButton)?.toString())
    assertEquals(expectedReason, videoButton.tooltipText?.toString())

    assertFalse(audioContainer.isEnabled)
    assertFalse(audioButton.isEnabled)
    assertEquals(0.5f, audioContainer.alpha, 0.001f)
    assertEquals(expectedReason, ViewCompat.getStateDescription(audioButton)?.toString())
    assertEquals(expectedReason, audioButton.tooltipText?.toString())
  }

  @Test
  fun `rebinding with calling re-enabled restores alpha enabled state and clears disabled reason`() {
    viewHolder.bind(
      ButtonStripPreference.Model(
        state = ButtonStripPreference.State(
          isMessageAvailable = true,
          isVideoAvailable = true,
          isAudioAvailable = true,
          isAudioSecure = true,
          isVideoEnabled = false,
          isAudioEnabled = false,
          isCallingDisabled = true
        ),
        enabled = true
      )
    )

    viewHolder.bind(
      ButtonStripPreference.Model(
        state = ButtonStripPreference.State(
          isMessageAvailable = true,
          isVideoAvailable = true,
          isAudioAvailable = true,
          isAudioSecure = true,
          isVideoEnabled = true,
          isAudioEnabled = true,
          isCallingDisabled = false
        ),
        enabled = true
      )
    )

    val videoContainer = rootView.findViewById<View>(R.id.button_strip_video_container)
    val videoButton = rootView.findViewById<View>(R.id.start_video)
    val audioContainer = rootView.findViewById<View>(R.id.button_strip_audio_container)
    val audioButton = rootView.findViewById<View>(R.id.start_audio)

    assertTrue(videoContainer.isEnabled)
    assertTrue(videoButton.isEnabled)
    assertEquals(1.0f, videoContainer.alpha, 0.001f)
    assertNull(ViewCompat.getStateDescription(videoButton))
    assertNull(videoButton.tooltipText)

    assertTrue(audioContainer.isEnabled)
    assertTrue(audioButton.isEnabled)
    assertEquals(1.0f, audioContainer.alpha, 0.001f)
    assertNull(ViewCompat.getStateDescription(audioButton))
    assertNull(audioButton.tooltipText)
  }
}
