/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms

import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.os.SystemClock
import androidx.appcompat.R as AppCompatR
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.textfield.TextInputLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.thoughtcrime.securesms.crypto.DeviceLockedException
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class PassphrasePromptActivityTest {

  @Test
  fun promptContentClearsActionBarWithoutAccumulatingMargin() {
    ActivityScenario.launch(PassphrasePromptActivity::class.java).use { scenario ->
      val originalClearance = assertPromptClearsActionBar(scenario)

      scenario.moveToState(Lifecycle.State.CREATED)
      scenario.moveToState(Lifecycle.State.RESUMED)
      assertEquals("Resuming must not move the form", originalClearance, assertPromptClearsActionBar(scenario))

      scenario.recreate()
      assertEquals("Recreating must not move the form", originalClearance, assertPromptClearsActionBar(scenario))
    }
  }

  @Test
  fun lockedDeviceDenialShowsRetryAfterUnlockMessage() {
    ActivityScenario.launch(PassphrasePromptActivity::class.java).use { scenario ->
      scenario.onActivity { activity ->
        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        activity.showPassphraseFailure(DeviceLockedException())
        val layout = activity.findViewById<TextInputLayout>(R.id.passphrase_layout)
        assertEquals(
          activity.getString(R.string.PassphrasePromptActivity_device_must_be_unlocked),
          layout.error.toString()
        )
        assertTrue("The passphrase form should be enabled for retry", layout.isEnabled)
        val passphraseInput = activity.findViewById<View>(R.id.passphrase_input)
        assertTrue(passphraseInput.isEnabled)
        activity.getSystemService(InputMethodManager::class.java)
          .hideSoftInputFromWindow(passphraseInput.windowToken, 0)
        passphraseInput.clearFocus()
      }

      val holdSeconds = InstrumentationRegistry.getArguments()
        .getString("holdPassphraseRetryScreenSeconds")?.toLongOrNull() ?: 0L
      if (holdSeconds > 0) {
        android.util.Log.i("PassphrasePromptActivityTest", "RETRY_UI_SCREEN_READY")
        SystemClock.sleep(holdSeconds * 1_000L)
      }

      scenario.onActivity { activity ->
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
      }
    }
  }

  private fun assertPromptClearsActionBar(scenario: ActivityScenario<PassphrasePromptActivity>): Int {
    InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    var clearance = 0
    scenario.onActivity { activity ->
      val header = activity.findViewById<View>(R.id.header_text)
      val actionBar = activity.findViewById<View>(AppCompatR.id.action_bar_container)
      val root = activity.findViewById<View>(R.id.password_auth_container)

      val headerLocation = IntArray(2)
      val actionBarLocation = IntArray(2)
      val rootLocation = IntArray(2)
      header.getLocationOnScreen(headerLocation)
      actionBar.getLocationOnScreen(actionBarLocation)
      root.getLocationOnScreen(rootLocation)

      val actionBarBottom = actionBarLocation[1] + actionBar.height
      clearance = rootLocation[1] - actionBarBottom
      assertTrue("Action bar must be laid out", actionBar.height > 0)
      assertTrue(
        "Unlock form starts behind the action bar: headerTop=${headerLocation[1]}, actionBarBottom=$actionBarBottom, rootTop=${rootLocation[1]}",
        clearance >= 0
      )
      val expectedClearance = (8 * activity.resources.displayMetrics.density).roundToInt()
      assertEquals("Unlock form should preserve its 8dp XML spacing below the action bar", expectedClearance, clearance)
      assertTrue(
        "Unlock form header overlaps the action bar: headerTop=${headerLocation[1]}, actionBarBottom=$actionBarBottom",
        headerLocation[1] >= actionBarBottom
      )
    }
    return clearance
  }
}
