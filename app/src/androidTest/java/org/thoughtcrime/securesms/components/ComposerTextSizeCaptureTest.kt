/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components

import android.content.Intent
import android.os.SystemClock
import android.util.TypedValue
import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.net.Networking
import org.thoughtcrime.securesms.profiles.ProfileName
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.SignalActivityRule
import java.util.concurrent.TimeUnit

/** Offline, synthetic-data fixture for capturing the actual conversation composer on device. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 35)
class ComposerTextSizeCaptureTest {
  @get:Rule val harness = SignalActivityRule(othersCount = 1, networkEnabled = false)

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  @Test
  fun captureComposerAtTwoChatFontSizes() {
    assumeTrue(InstrumentationRegistry.getArguments().getString("composerCapture") == "true")
    assertFalse("Network must be disabled", Networking.isEnabled)
    val recipientId = harness.others.single()
    SignalDatabase.recipients.setNicknameAndNote(recipientId, ProfileName.fromParts("Alex", ""), "")
    val recipient = Recipient.resolved(recipientId)
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(recipient)
    val settings = SignalStore.settings
    val previousSize = settings.messageFontSize
    val previousScreenSecurity = settings.isScreenSecurityEnabled

    try {
      settings.isScreenSecurityEnabled = false
      AppDependencies.networkManager.setNetworkEnabled(false)
      for (size in listOf(14, 22)) {
        settings.messageFontSize = size
        SignalStore.blockUntilAllWritesFinished()
        val intent = ConversationIntents.createBuilderSync(harness.context, recipientId, threadId)
          .withDraftText("The composer stays local for this screenshot.")
          .build()
        harness.context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val activity = awaitComposer(size)
        try {
          println("COMPOSER_CAPTURE_READY size=$size holdSeconds=30")
          // The coordinator captures with agent-device while this test keeps the activity resumed.
          TimeUnit.SECONDS.sleep(30)
        } finally {
          instrumentation.runOnMainSync { activity.finish() }
          instrumentation.waitForIdleSync()
        }
      }
    } finally {
      settings.messageFontSize = previousSize
      settings.isScreenSecurityEnabled = previousScreenSecurity
      SignalStore.blockUntilAllWritesFinished()
    }
  }

  private fun awaitComposer(size: Int): MainActivity {
    val deadline = SystemClock.uptimeMillis() + 15_000
    while (SystemClock.uptimeMillis() < deadline) {
      var ready: MainActivity? = null
      instrumentation.runOnMainSync {
        val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
          .filterIsInstance<MainActivity>()
          .singleOrNull() ?: return@runOnMainSync
        val editor = activity.findViewById<ComposeText>(R.id.embedded_text_editor)
        if (editor == null || !editor.isShown) return@runOnMainSync
        val expectedSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size.toFloat(), editor.resources.displayMetrics)
        assertEquals(expectedSize, editor.textSize, 0.01f)
        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        ready = activity
      }
      ready?.let { return it }
      SystemClock.sleep(100)
    }
    error("The offline fixture did not display the conversation composer")
  }

}
