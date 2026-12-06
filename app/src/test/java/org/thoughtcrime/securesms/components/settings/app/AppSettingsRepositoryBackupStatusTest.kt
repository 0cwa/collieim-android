/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.appsettings.home.BackupFailureState
import org.signal.core.util.logging.Log
import org.signal.storage.keyvalue.KeyValueDataSet
import org.signal.storage.keyvalue.KeyValueStore
import org.signal.storage.keyvalue.MockKeyValuePersistentStorage
import org.thoughtcrime.securesms.jobs.LocalArchiveJob
import org.thoughtcrime.securesms.keyvalue.BackupValues
import org.thoughtcrime.securesms.keyvalue.CollieBarkupValues
import org.thoughtcrime.securesms.testutil.DirectExecutor
import org.thoughtcrime.securesms.testutil.EmptyLogger

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class AppSettingsRepositoryBackupStatusTest {

  private fun createBackupValues(): BackupValues {
    Log.initialize(EmptyLogger())
    val data = KeyValueDataSet().apply {
      putBoolean("backup.messageBackupInitialized", true)
      putBoolean("backup.v1BackupPassphraseMigrated", true)
    }
    val store = KeyValueStore(MockKeyValuePersistentStorage.withDataSet(data), DirectExecutor())
    return BackupValues(store, ApplicationProvider.getApplicationContext())
  }

  private fun isLocalV2Healthy(backup: BackupValues): Boolean {
    return AppSettingsRepository.evaluateLastBackupSuccessful(
      backupFailureState = BackupFailureState.NONE,
      remoteEnabled = false,
      remoteInvalidVersion = false,
      remoteLastBackupTime = -1L,
      localV2Enabled = backup.newLocalBackupsEnabled,
      localV2LastBackupFailed = backup.newLocalBackupsLastBackupFailed,
      localV2LastBackupTime = backup.newLocalBackupsLastBackupTime,
      barkupStatus = null,
      barkupLastSuccess = 0L
    )
  }

  @Test
  fun `returns false when no backup method is enabled`() {
    assertThat(
      AppSettingsRepository.evaluateLastBackupSuccessful(
        backupFailureState = BackupFailureState.NONE,
        remoteEnabled = false,
        remoteInvalidVersion = false,
        remoteLastBackupTime = 1_000L,
        localV2Enabled = false,
        localV2LastBackupFailed = false,
        localV2LastBackupTime = 1_000L,
        barkupStatus = null,
        barkupLastSuccess = 0L
      )
    ).isFalse()
  }

  @Test
  fun `returns false when enabled backup has not completed yet`() {
    assertThat(
      AppSettingsRepository.evaluateLastBackupSuccessful(
        backupFailureState = BackupFailureState.NONE,
        remoteEnabled = true,
        remoteInvalidVersion = false,
        remoteLastBackupTime = -1L,
        localV2Enabled = true,
        localV2LastBackupFailed = false,
        localV2LastBackupTime = -1L,
        barkupStatus = CollieBarkupValues.Status.READY,
        barkupLastSuccess = 0L
      )
    ).isFalse()
  }

  @Test
  fun `returns true when remote backup succeeded cleanly`() {
    assertThat(
      AppSettingsRepository.evaluateLastBackupSuccessful(
        backupFailureState = BackupFailureState.NONE,
        remoteEnabled = true,
        remoteInvalidVersion = false,
        remoteLastBackupTime = 1_000L,
        localV2Enabled = false,
        localV2LastBackupFailed = false,
        localV2LastBackupTime = -1L,
        barkupStatus = null,
        barkupLastSuccess = 0L
      )
    ).isTrue()
  }

  @Test
  fun `returns true when local V2 backup succeeded cleanly`() {
    assertThat(
      AppSettingsRepository.evaluateLastBackupSuccessful(
        backupFailureState = BackupFailureState.NONE,
        remoteEnabled = false,
        remoteInvalidVersion = false,
        remoteLastBackupTime = -1L,
        localV2Enabled = true,
        localV2LastBackupFailed = false,
        localV2LastBackupTime = 2_000L,
        barkupStatus = null,
        barkupLastSuccess = 0L
      )
    ).isTrue()
  }

  @Test
  fun `returns true when Barkup succeeded cleanly`() {
    assertThat(
      AppSettingsRepository.evaluateLastBackupSuccessful(
        backupFailureState = BackupFailureState.NONE,
        remoteEnabled = false,
        remoteInvalidVersion = false,
        remoteLastBackupTime = -1L,
        localV2Enabled = false,
        localV2LastBackupFailed = false,
        localV2LastBackupTime = -1L,
        barkupStatus = CollieBarkupValues.Status.READY,
        barkupLastSuccess = 3_000L
      )
    ).isTrue()
  }

  @Test
  fun `returns false when any enabled backup failed even if another succeeded`() {
    assertThat(
      AppSettingsRepository.evaluateLastBackupSuccessful(
        backupFailureState = BackupFailureState.COULD_NOT_COMPLETE_BACKUP,
        remoteEnabled = true,
        remoteInvalidVersion = false,
        remoteLastBackupTime = 1_000L,
        localV2Enabled = true,
        localV2LastBackupFailed = false,
        localV2LastBackupTime = 2_000L,
        barkupStatus = null,
        barkupLastSuccess = 0L
      )
    ).isFalse()

    assertThat(
      AppSettingsRepository.evaluateLastBackupSuccessful(
        backupFailureState = BackupFailureState.NONE,
        remoteEnabled = true,
        remoteInvalidVersion = false,
        remoteLastBackupTime = 1_000L,
        localV2Enabled = true,
        localV2LastBackupFailed = true,
        localV2LastBackupTime = 2_000L,
        barkupStatus = null,
        barkupLastSuccess = 0L
      )
    ).isFalse()

    assertThat(
      AppSettingsRepository.evaluateLastBackupSuccessful(
        backupFailureState = BackupFailureState.NONE,
        remoteEnabled = false,
        remoteInvalidVersion = false,
        remoteLastBackupTime = -1L,
        localV2Enabled = true,
        localV2LastBackupFailed = false,
        localV2LastBackupTime = 2_000L,
        barkupStatus = CollieBarkupValues.Status.FAILED,
        barkupLastSuccess = 3_000L
      )
    ).isFalse()
  }

  @Test
  fun `cancelling a local backup does not mark it failed`() {
    val backup = createBackupValues()
    backup.newLocalBackupsEnabled = true
    LocalArchiveJob.recordSuccessUnlessCanceled(isCanceled = false, timestampMs = 5_000L, backup = backup)
    assertThat(isLocalV2Healthy(backup)).isTrue()

    LocalArchiveJob.recordFailureUnlessCanceled(isCanceled = true, backup = backup)
    assertThat(backup.newLocalBackupsLastBackupFailed).isFalse()
    assertThat(isLocalV2Healthy(backup)).isTrue()

    LocalArchiveJob.recordFailureUnlessCanceled(isCanceled = false, backup = backup)
    assertThat(backup.newLocalBackupsLastBackupFailed).isTrue()
    assertThat(isLocalV2Healthy(backup)).isFalse()
  }

  @Test
  fun `disabling and re-enabling local backups clears stale timestamp and failure state`() {
    val backup = createBackupValues()
    backup.newLocalBackupsEnabled = true
    LocalArchiveJob.recordSuccessUnlessCanceled(isCanceled = false, timestampMs = 5_000L, backup = backup)
    assertThat(isLocalV2Healthy(backup)).isTrue()

    // Disable local backups and clear cached status; simulate a late-canceling job.
    backup.newLocalBackupsEnabled = false
    backup.resetNewLocalBackupsStatus()
    LocalArchiveJob.recordFailureUnlessCanceled(isCanceled = true, backup = backup)
    LocalArchiveJob.recordSuccessUnlessCanceled(isCanceled = true, timestampMs = 6_000L, backup = backup)

    assertThat(backup.newLocalBackupsLastBackupTime).isEqualTo(0L)
    assertThat(backup.newLocalBackupsLastBackupFailed).isFalse()
    assertThat(isLocalV2Healthy(backup)).isFalse()

    // Re-enable before any new backup finishes: no stale green indicator.
    backup.resetNewLocalBackupsStatus()
    backup.newLocalBackupsEnabled = true
    assertThat(backup.newLocalBackupsLastBackupTime).isEqualTo(0L)
    assertThat(backup.newLocalBackupsLastBackupFailed).isFalse()
    assertThat(isLocalV2Healthy(backup)).isFalse()

    // Once a new backup succeeds, the green indicator appears.
    LocalArchiveJob.recordSuccessUnlessCanceled(isCanceled = false, timestampMs = 7_000L, backup = backup)
    assertThat(isLocalV2Healthy(backup)).isTrue()
  }
}
