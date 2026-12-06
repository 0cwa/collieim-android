/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app

import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Test
import org.signal.appsettings.home.BackupFailureState
import org.thoughtcrime.securesms.keyvalue.CollieBarkupValues

class AppSettingsRepositoryBackupStatusTest {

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
}
