/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.components.settings.app.collie

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.mockk.every
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.unmockkConstructor
import io.mockk.unmockkStatic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.signal.appsettings.routes.AppSettingsRoute
import org.signal.core.ui.biometrics.BiometricDeviceAuthentication
import org.signal.core.ui.biometrics.BiometricDeviceLockContract
import org.signal.remoteconfig.RemoteConfig
import org.signal.signallogin.R as SignalLoginR
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.components.settings.app.AppSettingsActivity
import org.thoughtcrime.securesms.components.settings.app.AppSettingsNavigationActivity
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.testing.RawFlag
import org.thoughtcrime.securesms.testing.RemoteConfigForTest
import org.thoughtcrime.securesms.testing.SignalActivityRule
import org.thoughtcrime.securesms.util.BackupUtil

@RemoteConfigForTest(rawFlags = [RawFlag(RemoteConfig.APP_SETTINGS_NAVIGATION_KEY, "true")])
class BackupKeyPromptOwnershipTest {
  @get:Rule val harness = SignalActivityRule(othersCount = 0, networkEnabled = false)
  @get:Rule val compose = createComposeRule()

  @Test
  fun onDeviceRecoveryKeyRequiresOneChallengeOnEveryEntry() {
    val context = harness.context
    val enabled = SignalStore.backup.newLocalBackupsEnabled
    val protectionEnabled = BackupKeyAuthentication.isEnabled(context)
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    mockkStatic(BackupUtil::class)
    mockkConstructor(BiometricDeviceAuthentication::class, BiometricDeviceLockContract::class)
    try {
      every { BackupUtil.canUserAccessUnifiedBackupDirectory(any()) } returns true
      every { anyConstructed<BiometricDeviceAuthentication>().shouldShowEducationSheet(any()) } returns false
      every { anyConstructed<BiometricDeviceAuthentication>().authenticate(any(), any(), any()) } answers {
        thirdArg<() -> Unit>().invoke()
        true
      }
      every { anyConstructed<BiometricDeviceLockContract>().createIntent(any(), any()) } answers { Intent(TEST_CHALLENGE) }
      SignalStore.backup.newLocalBackupsEnabled = true
      BackupKeyAuthentication.setEnabled(context, true)

      val entry = context.getString(R.string.UnifiedOnDeviceBackupsSettingsScreen__view_recovery_key)
      val unlock = context.getString(R.string.RemoteBackupsSettingsFragment__unlock_to_view_backup_key)
      ActivityScenario.launch<AppSettingsNavigationActivity>(AppSettingsActivity.backups(context)).use { scenario ->
        repeat(2) {
          respondToChallenge(instrumentation, Activity.RESULT_CANCELED) {
            openRecoveryKeyRow(entry)
            compose.onNodeWithText(unlock).assertExists()
            compose.onNodeWithTag(KEY_SCREEN).assertDoesNotExist()
          }
          respondToChallenge(instrumentation, Activity.RESULT_OK) {
            compose.onNodeWithText(unlock).performClick()
            compose.onNodeWithTag(KEY_SCREEN).assertExists()
          }
          scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
          compose.waitForIdle()
        }
      }
      val directEntry = AppSettingsNavigationActivity.createIntent(context, AppSettingsRoute.BackupsRoute.DisplayKey())
      respondToChallenge(instrumentation, Activity.RESULT_CANCELED) {
        ActivityScenario.launch<AppSettingsNavigationActivity>(directEntry).use {
          compose.onNodeWithText(unlock).assertExists()
          compose.onNodeWithTag(KEY_SCREEN).assertDoesNotExist()
        }
      }

      // SignalActivityRule created this account offline for this test.
      SignalStore.account.clearE164AndPni()
      assertTrue(SignalStore.account.isPhoneNumberless)
      val loginTitle = context.getString(SignalLoginR.string.SignalLoginViewDetailsScreen__signal_login)
      ActivityScenario.launch<AppSettingsNavigationActivity>(AppSettingsActivity.backups(context)).use {
        respondToChallenge(instrumentation, Activity.RESULT_OK) {
          openRecoveryKeyRow(entry)
          compose.onNodeWithText(loginTitle).assertExists()
        }
      }
    } finally {
      BackupKeyAuthentication.setEnabled(context, protectionEnabled)
      SignalStore.backup.newLocalBackupsEnabled = enabled
      unmockkConstructor(BiometricDeviceAuthentication::class, BiometricDeviceLockContract::class)
      unmockkStatic(BackupUtil::class)
    }
  }

  private fun openRecoveryKeyRow(entry: String) {
    if (compose.onAllNodesWithText(entry).fetchSemanticsNodes().isEmpty()) {
      compose.onNode(hasScrollAction()).performScrollToNode(hasText(entry))
    }
    compose.onNodeWithText(entry).performClick()
  }

  private fun respondToChallenge(instrumentation: Instrumentation, response: Int, block: () -> Unit) {
    val monitor = instrumentation.addMonitor(IntentFilter(TEST_CHALLENGE), Instrumentation.ActivityResult(response, null), true)
    try {
      block()
      compose.waitForIdle()
      assertEquals("credential challenges for this action", 1, monitor.hits)
    } finally {
      instrumentation.removeMonitor(monitor)
    }
  }

  private companion object {
    const val TEST_CHALLENGE = "im.collie.test.RECOVERY_KEY_CREDENTIAL"
    const val KEY_SCREEN = "message-backups-key-record-screen-lazy-column"
  }
}
