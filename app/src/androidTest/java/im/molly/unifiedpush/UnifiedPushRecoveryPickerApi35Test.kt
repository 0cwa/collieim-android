package im.molly.unifiedpush

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.thoughtcrime.securesms.testing.SignalActivityRule
import org.junit.Rule

/** Runs the real recovery Activity and Android resolver with only the instrumentation APK as a synthetic provider. */
@RunWith(AndroidJUnit4::class)
class UnifiedPushRecoveryPickerApi35Test {
  @get:Rule val harness = SignalActivityRule(othersCount = 0, networkEnabled = false)

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context: Context get() = instrumentation.targetContext

  @SdkSuppress(minSdkVersion = 35)
  @Test
  fun chooser_cancel_keeps_the_saved_distributor_unchanged() {
    val fixtureProvider = instrumentation.context.packageName
    assertTrue("synthetic provider must be installed", runCatching { context.packageManager.getPackageInfo(fixtureProvider, 0) }.isSuccess)
    val savedBefore = UnifiedPushDistributor.savedDistributorSnapshot(context)
    val intent = UnifiedPushRecoveryDistributorLinkActivity.Contract(useDefault = false).createIntent(context, Unit)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    ActivityScenario.launch<UnifiedPushRecoveryDistributorLinkActivity>(intent).use {
      assertTrue("Android resolver chooser was not shown", waitForText("Test distributor"))
      instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
      instrumentation.waitForIdleSync()
    }

    assertEquals(savedBefore, UnifiedPushDistributor.savedDistributorSnapshot(context))
  }

  private fun waitForText(text: String): Boolean {
    val deadline = SystemClock.uptimeMillis() + 5_000
    while (SystemClock.uptimeMillis() < deadline) {
      instrumentation.waitForIdleSync()
      val root: AccessibilityNodeInfo? = instrumentation.uiAutomation.rootInActiveWindow
      if (root?.findAccessibilityNodeInfosByText(text)?.isNotEmpty() == true) return true
      SystemClock.sleep(100)
    }
    return false
  }
}

/** Test-only handler makes the Android system resolver offer the instrumentation package. */
class RecoveryPickerFixtureLinkActivity : Activity()
