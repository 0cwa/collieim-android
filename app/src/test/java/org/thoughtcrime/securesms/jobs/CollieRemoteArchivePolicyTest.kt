/* Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.jobs

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.thoughtcrime.securesms.components.settings.app.backups.local.LocalBackupsSettingsState

class CollieRemoteArchivePolicyTest {
  @Test
  fun backupTimeIsVisibleForEitherBackup() {
    assertFalse(LocalBackupsSettingsState().showBackupTime)
    assertTrue(LocalBackupsSettingsState(barkupEnabled = true).showBackupTime)
    assertTrue(LocalBackupsSettingsState(backupsEnabled = true).showBackupTime)
  }

  @Test
  fun transientFailuresRetryAndTerminalStatusesFail() {
    assertTrue(CollieRemoteArchiveJob.shouldRetry(null))
    assertTrue(CollieRemoteArchiveJob.shouldRetry(503))
    listOf(400, 401, 403, 507).forEach { assertFalse(CollieRemoteArchiveJob.shouldRetry(it)) }
  }

  @Test
  fun legacyQueueCancellationCannotCancelPreparation() {
    assertNotEquals(LocalBackupJob.QUEUE, CollieRemoteArchiveJob.PREPARATION_QUEUE)
    assertNotEquals(CollieRemoteArchiveJob.TRANSFER_QUEUE, CollieRemoteArchiveJob.PREPARATION_QUEUE)
  }
}
