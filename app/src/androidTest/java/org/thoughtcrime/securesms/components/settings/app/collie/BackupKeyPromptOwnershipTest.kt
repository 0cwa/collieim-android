/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.components.settings.app.collie

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.Environment
import android.provider.MediaStore
import android.view.WindowManager
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import arrow.core.right
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkConstructor
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.signal.appsettings.routes.AppSettingsRoute
import org.signal.core.ui.biometrics.BiometricDeviceAuthentication
import org.signal.core.ui.biometrics.BiometricDeviceLockContract
import org.signal.core.util.billing.BillingResponseCode
import org.signal.network.NetworkResult
import org.signal.network.api.ArchiveApiV2
import org.signal.remoteconfig.RemoteConfig
import org.signal.signallogin.R as SignalLoginR
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.backup.v2.BackupRepository
import org.thoughtcrime.securesms.backup.v2.MessageBackupTier
import org.thoughtcrime.securesms.backup.v2.ui.subscription.MessageBackupsType
import org.thoughtcrime.securesms.components.settings.app.AppSettingsActivity
import org.thoughtcrime.securesms.components.settings.app.AppSettingsNavigationActivity
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.testing.RawFlag
import org.thoughtcrime.securesms.testing.RemoteConfigForTest
import org.thoughtcrime.securesms.testing.SignalActivityRule
import org.thoughtcrime.securesms.util.BackupUtil

@RemoteConfigForTest(rawFlags = [RawFlag(RemoteConfig.APP_SETTINGS_NAVIGATION_KEY, "true")])
class BackupKeyPromptOwnershipTest {
  @get:Rule val harness = SignalActivityRule(othersCount = 0, networkEnabled = false)
  @get:Rule val compose = createEmptyComposeRule()

  private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
  private val recoveryRow get() = harness.context.getString(R.string.UnifiedOnDeviceBackupsSettingsScreen__view_recovery_key)
  private val unlock get() = harness.context.getString(R.string.RemoteBackupsSettingsFragment__unlock_to_view_backup_key)

  @Test
  fun onDeviceRecoveryKeyRequiresOneChallengeOnEveryEntry() = withSyntheticCredentials {
    ActivityScenario.launch<AppSettingsNavigationActivity>(AppSettingsActivity.backupsSettings(harness.context)).use { scenario ->
      settingsRow(harness.context.getString(R.string.RemoteBackupsSettingsFragment__on_device_backups)).performClick()
      assertProtectedRecoveryKeyEntries(scenario, recoveryRow)
    }
  }

  @Test
  fun signalSecureBackupsRecoveryKeyRequiresOneChallengeOnEveryEntry() = withSyntheticCredentials {
    withFreeSecureBackups {
      ActivityScenario.launch<AppSettingsNavigationActivity>(AppSettingsActivity.backupsSettings(harness.context)).use { scenario ->
        compose.onNodeWithText(harness.context.getString(R.string.RemoteBackupsSettingsFragment__signal_backups)).assertExists()
        settingsRow(harness.context.getString(R.string.BackupsSettingsFragment_view_settings)).performClick()
        compose.onNodeWithText(harness.context.getString(R.string.RemoteBackupsSettingsFragment__secure_backups)).assertExists()
        assertProtectedRecoveryKeyEntries(scenario, harness.context.getString(R.string.RemoteBackupsSettingsFragment__view_backup_key))
      }
    }
  }

  private fun assertProtectedRecoveryKeyEntries(scenario: ActivityScenario<AppSettingsNavigationActivity>, entry: String) {
    repeat(2) {
      respondToChallenge(Activity.RESULT_CANCELED) {
        settingsRow(entry).assertExists().performClick()
        compose.onNodeWithText(unlock).assertExists()
        compose.onNodeWithTag(KEY_SCREEN).assertDoesNotExist()
      }
      respondToChallenge(Activity.RESULT_OK) {
        compose.onNodeWithText(unlock).performClick()
        compose.onNodeWithTag(KEY_SCREEN).assertExists()
      }
      scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
      compose.waitForIdle()
      compose.onNodeWithTag(KEY_SCREEN).assertDoesNotExist()
    }
  }

  @Test
  fun unprotectedRecoveryKeyRetainsItsSourceChallenge() = withSyntheticCredentials {
    BackupKeyAuthentication.setEnabled(harness.context, false)
    ActivityScenario.launch<AppSettingsNavigationActivity>(AppSettingsActivity.backups(harness.context)).use {
      respondToChallenge(Activity.RESULT_CANCELED) {
        settingsRow(recoveryRow).performClick()
        compose.onNodeWithText(recoveryRow).assertExists()
        compose.onNodeWithTag(KEY_SCREEN).assertDoesNotExist()
      }
      respondToChallenge(Activity.RESULT_OK) {
        settingsRow(recoveryRow).performClick()
        compose.onNodeWithTag(KEY_SCREEN).assertExists()
      }
    }
  }

  @Test
  fun directRecoveryKeyEntryRequiresAuthentication() = withSyntheticCredentials {
    val directEntry = AppSettingsNavigationActivity.createIntent(harness.context, AppSettingsRoute.BackupsRoute.DisplayKey())
      .setAction(Intent.ACTION_VIEW)
    ActivityScenario.launch<AppSettingsNavigationActivity>(AppSettingsActivity.backups(harness.context)).use { scenario ->
      respondToChallenge(Activity.RESULT_CANCELED) {
        scenario.onActivity { it.startActivity(directEntry) }
        compose.waitUntil(10_000) {
          compose.onAllNodesWithText(unlock).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onNodeWithTag(KEY_SCREEN).assertDoesNotExist()
        captureGuardedScreen()
      }
    }
  }

  @Test
  fun phoneNumberlessRecoveryKeyRequiresOneChallenge() = withSyntheticCredentials {
    // SignalActivityRule created this account offline for this test.
    SignalStore.account.clearE164AndPni()
    assertTrue(SignalStore.account.isPhoneNumberless)
    val loginTitle = harness.context.getString(SignalLoginR.string.SignalLoginViewDetailsScreen__signal_login)
    ActivityScenario.launch<AppSettingsNavigationActivity>(AppSettingsActivity.backups(harness.context)).use {
      respondToChallenge(Activity.RESULT_OK) {
        settingsRow(recoveryRow).performClick()
        compose.onNodeWithText(loginTitle).assertExists()
      }
    }
  }

  private fun withFreeSecureBackups(block: () -> Unit) {
    val backup = SignalStore.backup
    val billingApi = AppDependencies.billingApi
    mockkObject(backup, BackupRepository)
    try {
      // The tier setter also changes backup history. Scope the active plan to this scenario.
      every { backup.backupTier } returns MessageBackupTier.FREE
      every { backup.latestBackupTier } returns MessageBackupTier.FREE
      every { BackupRepository.getFreeType() } returns NetworkResult.Success(MessageBackupsType.Free(mediaRetentionDays = 30))
      coEvery { billingApi.getApiAvailability() } returns BillingResponseCode.BILLING_UNAVAILABLE
      block()
    } finally {
      clearMocks(billingApi)
      unmockkObject(backup, BackupRepository)
    }
  }

  private fun withSyntheticCredentials(block: () -> Unit) {
    val context = harness.context
    val enabled = SignalStore.backup.newLocalBackupsEnabled
    val protectionEnabled = BackupKeyAuthentication.isEnabled(context)
    mockkStatic(BackupUtil::class)
    val archiveService = AppDependencies.archiveService
    mockkConstructor(BiometricDeviceAuthentication::class, BiometricDeviceLockContract::class)
    try {
      coEvery { archiveService.getKeyRotationLimit() } returns ArchiveApiV2.KeyRotationLimit(hasPermitsRemaining = true).right()
      every { BackupUtil.canUserAccessUnifiedBackupDirectory(any()) } returns true
      every { anyConstructed<BiometricDeviceAuthentication>().shouldShowEducationSheet(any()) } returns false
      every { anyConstructed<BiometricDeviceAuthentication>().authenticate(any(), any(), any()) } answers {
        thirdArg<() -> Unit>().invoke()
        true
      }
      every { anyConstructed<BiometricDeviceLockContract>().createIntent(any(), any()) } answers { Intent(TEST_CHALLENGE) }
      SignalStore.backup.newLocalBackupsEnabled = true
      BackupKeyAuthentication.setEnabled(context, true)

      block()
    } finally {
      BackupKeyAuthentication.setEnabled(context, protectionEnabled)
      SignalStore.backup.newLocalBackupsEnabled = enabled
      unmockkConstructor(BiometricDeviceAuthentication::class, BiometricDeviceLockContract::class)
      clearMocks(archiveService)
      unmockkStatic(BackupUtil::class)
    }
  }

  private fun captureGuardedScreen() {
    val secureFlag = WindowManager.LayoutParams.FLAG_SECURE
    lateinit var activity: AppSettingsNavigationActivity
    var wasSecure = false
    instrumentation.runOnMainSync {
      activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
        .filterIsInstance<AppSettingsNavigationActivity>()
        .single()
      wasSecure = activity.window.attributes.flags and secureFlag != 0
      activity.window.clearFlags(secureFlag)
      activity.window.decorView.postInvalidateOnAnimation()
    }
    try {
      compose.waitForIdle()
      compose.onNodeWithText(unlock).assertExists()
      compose.onNodeWithTag(KEY_SCREEN).assertDoesNotExist()
      val automation = instrumentation.uiAutomation
      automation.waitForIdle(500, 5_000)
      val bitmap = checkNotNull(automation.takeScreenshot(activity.window))
      try {
        val resolver = harness.context.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
          put(MediaStore.MediaColumns.DISPLAY_NAME, "backup-recovery-key-guarded.png")
          put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
          put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }))
        checkNotNull(resolver.openOutputStream(uri)).use {
          assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
      } finally {
        bitmap.recycle()
      }
    } finally {
      instrumentation.runOnMainSync {
        if (wasSecure) activity.window.addFlags(secureFlag)
      }
    }
  }

  private fun settingsRow(entry: String): SemanticsNodeInteraction {
    if (compose.onAllNodesWithText(entry).fetchSemanticsNodes().isEmpty()) {
      compose.onNode(hasScrollAction()).performScrollToNode(hasText(entry))
    }
    return compose.onNodeWithText(entry)
  }

  private fun respondToChallenge(response: Int, block: () -> Unit) {
    val monitor = instrumentation.addMonitor(IntentFilter(TEST_CHALLENGE), Instrumentation.ActivityResult(response, null), true)
    try {
      block()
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
