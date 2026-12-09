/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components

import android.app.Application
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.widget.ImageViewCompat
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isGreaterThan
import assertk.assertions.isLessThan
import assertk.assertions.isLessThanOrEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.signal.core.ui.util.ThemeUtil
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.keyvalue.SettingsValues
import org.thoughtcrime.securesms.testutil.MockSignalStoreRule

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class InputPanelRecordingPauseTest {

  @get:Rule
  val signalStore = MockSignalStoreRule(relaxed = setOf(SettingsValues::class))

  private lateinit var activity: AppCompatActivity
  private lateinit var inputPanel: InputPanel
  private lateinit var recorderView: MicrophoneRecorderView
  private lateinit var recordingContainer: View
  private lateinit var microphone: ImageView
  private lateinit var recordTime: TextView
  private lateinit var recordPausedBadge: TextView
  private lateinit var recordPauseResume: ImageButton
  private lateinit var recordCancel: TextView
  private lateinit var recordAccessibilityStatus: TextView

  @Before
  fun setUp() {
    mockkObject(CollieFlags)
    every { CollieFlags.voiceNoteRecordingPause } returns true
    every { signalStore.settings.messageFontSize } returns 16
    every { signalStore.settings.isPreferSystemEmoji } returns true
    every { signalStore.settings.isEnterKeySends } returns false
    every { signalStore.settings.isIncognitoKeyboardEnabled } returns false

    ApplicationProvider.getApplicationContext<Application>().setTheme(R.style.Theme_Signal_DayNight_NoActionBar)
    activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
    activity.setTheme(R.style.Theme_Signal_DayNight_NoActionBar)

    inputPanel = LayoutInflater.from(activity).inflate(R.layout.conversation_input_panel, null) as InputPanel
    activity.setContentView(inputPanel)

    recorderView = inputPanel.findViewById(R.id.recorder_view)
    recordingContainer = inputPanel.findViewById(R.id.recording_container)
    microphone = inputPanel.findViewById(R.id.microphone)
    recordTime = inputPanel.findViewById(R.id.record_time)
    recordPausedBadge = inputPanel.findViewById(R.id.record_paused_badge)
    recordPauseResume = inputPanel.findViewById(R.id.record_pause_resume)
    recordCancel = inputPanel.findViewById(R.id.record_cancel)
    recordAccessibilityStatus = inputPanel.findViewById(R.id.record_accessibility_status)
  }

  @After
  fun tearDown() {
    unmockkObject(CollieFlags)
  }

  @Test
  fun pausingUpdatesLeadingIndicatorTimerDimmingBadgeButtonAndLiveRegion() {
    startLockedRecording()

    recordPauseResume.performClick()

    val mutedColor = ThemeUtil.getThemedColor(activity, com.google.android.material.R.attr.colorOnSurfaceVariant)
    val primaryColor = ThemeUtil.getThemedColor(activity, com.google.android.material.R.attr.colorPrimary)

    assertThat(recorderView.isRecordingPaused).isTrue()
    assertThat(shadowOf(microphone.drawable).createdFromResId).isEqualTo(org.signal.core.ui.R.drawable.symbol_pause_24)
    assertThat(ImageViewCompat.getImageTintList(microphone)?.defaultColor).isEqualTo(mutedColor)
    assertThat(microphone.animation).isNull()

    assertThat(recordTime.currentTextColor).isEqualTo(mutedColor)
    assertThat(recordTime.alpha).isLessThan(1f)

    assertThat(recordPausedBadge.visibility).isEqualTo(View.VISIBLE)
    assertThat(recordPausedBadge.text.toString()).isEqualTo(activity.getString(R.string.CollieVoiceNoteRecording__paused_badge))

    assertThat(shadowOf(recordPauseResume.drawable).createdFromResId).isEqualTo(org.signal.core.ui.R.drawable.symbol_mic_24)
    assertThat(ImageViewCompat.getImageTintList(recordPauseResume)?.defaultColor).isEqualTo(primaryColor)
    assertThat(recordPauseResume.isSelected).isTrue()
    assertThat(recordPauseResume.contentDescription).isEqualTo(activity.getString(R.string.CollieVoiceNoteRecording__resume))
    assertThat(ViewCompat.getStateDescription(recordPauseResume)).isEqualTo(activity.getString(R.string.CollieVoiceNoteRecording__paused))

    assertThat(ViewCompat.getAccessibilityLiveRegion(recordAccessibilityStatus)).isEqualTo(ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
    assertThat(recordAccessibilityStatus.visibility).isEqualTo(View.VISIBLE)
    assertThat(recordAccessibilityStatus.alpha).isGreaterThan(0f)
    assertThat(recordAccessibilityStatus.text.toString()).isEqualTo(activity.getString(R.string.CollieVoiceNoteRecording__paused))
  }

  @Test
  fun resumingRestoresActiveIndicatorTimerButtonAndAnnouncesRecording() {
    startLockedRecording()
    recordPauseResume.performClick()

    recordPauseResume.performClick()

    val redColor = ContextCompat.getColor(activity, org.signal.core.ui.R.color.red_500)
    val primaryTextColor = ThemeUtil.getThemedColor(activity, com.google.android.material.R.attr.colorOnSurface)
    val mutedColor = ThemeUtil.getThemedColor(activity, com.google.android.material.R.attr.colorOnSurfaceVariant)

    assertThat(recorderView.isRecordingPaused).isFalse()
    assertThat(shadowOf(microphone.drawable).createdFromResId).isEqualTo(R.drawable.ic_mic_24)
    assertThat(ImageViewCompat.getImageTintList(microphone)?.defaultColor).isEqualTo(redColor)
    assertThat(microphone.animation).isNotNull()

    assertThat(recordTime.currentTextColor).isEqualTo(primaryTextColor)
    assertThat(recordTime.alpha).isEqualTo(1f)

    assertThat(recordPausedBadge.visibility).isEqualTo(View.GONE)

    assertThat(shadowOf(recordPauseResume.drawable).createdFromResId).isEqualTo(org.signal.core.ui.R.drawable.symbol_pause_24)
    assertThat(ImageViewCompat.getImageTintList(recordPauseResume)?.defaultColor).isEqualTo(mutedColor)
    assertThat(recordPauseResume.isSelected).isFalse()
    assertThat(recordPauseResume.contentDescription).isEqualTo(activity.getString(R.string.CollieVoiceNoteRecording__pause))
    assertThat(ViewCompat.getStateDescription(recordPauseResume)).isEqualTo(activity.getString(R.string.CollieVoiceNoteRecording__recording))

    assertThat(recordAccessibilityStatus.text.toString()).isEqualTo(activity.getString(R.string.CollieVoiceNoteRecording__recording))
  }

  @Test
  fun cancelingWhilePausedResetsVisualAndAccessibilityState() {
    startLockedRecording()
    recordPauseResume.performClick()

    recordCancel.performClick()

    val redColor = ContextCompat.getColor(activity, org.signal.core.ui.R.color.red_500)
    val mutedColor = ThemeUtil.getThemedColor(activity, com.google.android.material.R.attr.colorOnSurfaceVariant)

    assertThat(recordPausedBadge.visibility).isEqualTo(View.GONE)
    assertThat(recordPauseResume.visibility).isEqualTo(View.GONE)
    assertThat(recordPauseResume.isSelected).isFalse()
    assertThat(shadowOf(recordPauseResume.drawable).createdFromResId).isEqualTo(org.signal.core.ui.R.drawable.symbol_pause_24)
    assertThat(ImageViewCompat.getImageTintList(recordPauseResume)?.defaultColor).isEqualTo(mutedColor)
    assertThat(ViewCompat.getStateDescription(recordPauseResume)).isNull()

    assertThat(shadowOf(microphone.drawable).createdFromResId).isEqualTo(R.drawable.ic_mic_24)
    assertThat(ImageViewCompat.getImageTintList(microphone)?.defaultColor).isEqualTo(redColor)
    assertThat(recordTime.alpha).isEqualTo(1f)

    assertThat(recordAccessibilityStatus.visibility).isEqualTo(View.GONE)
    assertThat(recordAccessibilityStatus.text.toString()).isEqualTo("")
  }

  @Test
  fun pausedBadgeAndControlsDoNotOverlapOn360dpScreen() {
    startLockedRecording()
    recordPauseResume.performClick()

    val widthPx = (360 * activity.resources.displayMetrics.density).toInt()
    inputPanel.measure(
      MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
    )
    inputPanel.layout(0, 0, inputPanel.measuredWidth, inputPanel.measuredHeight)

    assertThat(microphone.width).isGreaterThan(0)
    assertThat(recordTime.width).isGreaterThan(0)
    assertThat(recordPausedBadge.width).isGreaterThan(0)
    assertThat(recordPauseResume.width).isGreaterThan(0)
    assertThat(recordCancel.width).isGreaterThan(0)

    assertThat(microphone.right).isLessThanOrEqualTo(recordTime.left)
    assertThat(recordTime.right).isLessThanOrEqualTo(recordPausedBadge.left)
    assertThat(recordPausedBadge.right).isLessThanOrEqualTo(recordPauseResume.left)
    assertThat(recordPauseResume.right).isLessThanOrEqualTo(recordCancel.left)
    assertThat(recordCancel.right).isLessThanOrEqualTo(recordingContainer.width)
  }

  @Test
  fun stableFlagOffKeepsPauseUiAndBadgeHidden() {
    every { CollieFlags.voiceNoteRecordingPause } returns false

    startLockedRecording()
    recorderView.pauseAction()

    val redColor = ContextCompat.getColor(activity, org.signal.core.ui.R.color.red_500)
    val upstreamTimerColor = ContextCompat.getColor(activity, org.signal.core.ui.R.color.core_grey_60)

    assertThat(recordPauseResume.visibility).isEqualTo(View.GONE)
    assertThat(recordPausedBadge.visibility).isEqualTo(View.GONE)
    assertThat(recordAccessibilityStatus.visibility).isEqualTo(View.GONE)
    assertThat(shadowOf(microphone.drawable).createdFromResId).isEqualTo(R.drawable.ic_mic_24)
    assertThat(ImageViewCompat.getImageTintList(microphone)?.defaultColor).isEqualTo(redColor)
    assertThat(recordTime.currentTextColor).isEqualTo(upstreamTimerColor)
    assertThat(recordTime.alpha).isEqualTo(1f)
  }

  private fun startLockedRecording() {
    val stateField = MicrophoneRecorderView::class.java.getDeclaredField("state").apply { isAccessible = true }
    val runningLocked = MicrophoneRecorderView.State.valueOf("RUNNING_LOCKED")
    stateField.set(recorderView, runningLocked)
    inputPanel.onRecordPressed()
    inputPanel.onRecordLocked()
  }
}
