/* Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.jobs

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.thoughtcrime.securesms.backup.v2.drainBackupQueues
import org.thoughtcrime.securesms.components.settings.app.backups.local.LocalBackupsSettingsState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CollieRemoteArchivePolicyTest {
  @Test
  fun delayedFreshWorkerDoesNotDuplicateDeferredReplay() {
    val gate = BarkupQueueGate()
    val workers = ArrayDeque<Runnable>()
    var submissions = 0
    fun request() = enqueueFresh(gate, { workers.addLast(it) }, { true }, { submissions++ })

    request()
    val barrier = gate.beginBarrier()
    request()
    request()
    assertEquals(1, workers.size)
    if (gate.endBarrier(barrier)) request()
    while (workers.isNotEmpty()) workers.removeFirst().run()
    assertEquals(1, submissions)
  }

  @Test
  fun revokedEnrollmentPreventsDeferredReplay() {
    val gate = BarkupQueueGate()
    val workers = ArrayDeque<Runnable>()
    var enabled = true
    var submissions = 0
    fun request() = enqueueFresh(gate, { workers.addLast(it) }, { enabled }, { submissions++ })

    val barrier = gate.beginBarrier()
    request()
    enabled = false
    assertTrue(gate.endBarrier(barrier))
    request()
    while (workers.isNotEmpty()) workers.removeFirst().run()
    assertEquals(0, submissions)
    assertTrue(workers.isEmpty())
  }

  @Test
  fun rotationWaitsForAnAdmittedSubmissionBeforeCancelingAndDraining() {
    val gate = BarkupQueueGate()
    val addEntered = CountDownLatch(1)
    val releaseAdd = CountDownLatch(1)
    val rotationStarted = CountDownLatch(1)
    val barrierEntered = CountDownLatch(1)
    val executor = Executors.newFixedThreadPool(2)
    val activeJobs = mutableSetOf<String>()
    val events = mutableListOf<String>()
    try {
      val add = executor.submit {
        gate.schedule {
          addEntered.countDown()
          check(releaseAdd.await(5, TimeUnit.SECONDS))
          activeJobs.add(CollieRemoteArchiveJob.PREPARATION_QUEUE)
        }
      }
      assertTrue(addEntered.await(5, TimeUnit.SECONDS))
      val rotation = executor.submit {
        rotationStarted.countDown()
        val barrier = gate.beginBarrier()
        barrierEntered.countDown()
        try {
          runBlocking {
            drainBackupQueues(
              cancel = { events += "cancel" },
              isEmpty = { queues -> activeJobs.none { it in queues } },
              wait = { events += "drain"; activeJobs.clear() }
            )
          }
          events += "account entropy pool"
          events += "media root key"
        } finally {
          gate.endBarrier(barrier)
        }
      }
      assertTrue(rotationStarted.await(5, TimeUnit.SECONDS))
      assertFalse(barrierEntered.await(100, TimeUnit.MILLISECONDS))
      releaseAdd.countDown()
      add.get(5, TimeUnit.SECONDS)
      rotation.get(5, TimeUnit.SECONDS)
      assertEquals(listOf("cancel", "drain", "account entropy pool", "media root key"), events)
    } finally {
      releaseAdd.countDown()
      executor.shutdownNow()
    }
  }

  @Test
  fun rotationWaitsForBothCanceledBarkupQueuesBeforeWritingKeys() = runBlocking {
    val preparation = CollieRemoteArchiveJob.PREPARATION_QUEUE
    val transfer = CollieRemoteArchiveJob.TRANSFER_QUEUE
    val activeJobs = mutableSetOf(preparation, transfer)
    val writes = mutableListOf<String>()
    var canceled: Set<String> = emptySet()

    drainBackupQueues(
      cancel = { canceled = it },
      isEmpty = { queues -> activeJobs.none { it in queues } },
      wait = {
        assertTrue(writes.isEmpty())
        if (!activeJobs.remove(preparation)) activeJobs.remove(transfer)
      }
    )
    writes += "account entropy pool"
    writes += "media root key"

    assertEquals(setOf(LocalBackupJob.QUEUE, preparation, transfer), canceled)
    assertTrue(activeJobs.isEmpty())
    assertEquals(listOf("account entropy pool", "media root key"), writes)
  }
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

  @Test
  fun keyRotationBarrierBlocksSchedulingUntilReleased() {
    val gate = BarkupQueueGate()
    val scheduled = mutableListOf<String>()
    val beforeBarrier = checkNotNull(gate.currentEpoch())

    assertTrue(gate.schedule(beforeBarrier) { scheduled += "preparation" })
    val barrier = gate.beginBarrier()

    assertFalse(gate.schedule { scheduled += "external" })
    assertFalse(gate.schedule(beforeBarrier) { scheduled += "stale transfer" })
    assertEquals(listOf("preparation"), scheduled)

    assertFalse(gate.endBarrier(barrier))
    val afterBarrier = checkNotNull(gate.currentEpoch())
    assertFalse(gate.schedule(beforeBarrier) { scheduled += "stale transfer" })
    assertTrue(gate.schedule(afterBarrier) { scheduled += "new preparation" })
    assertEquals(listOf("preparation", "new preparation"), scheduled)
  }

  @Test
  fun freshRequestsDuringRotationCoalesceIntoOneReplay() {
    val gate = BarkupQueueGate()
    val barrier = gate.beginBarrier()
    assertFalse(gate.schedule(deferIfBarred = true) { error("Scheduled while barred") })
    assertFalse(gate.schedule(deferIfBarred = true) { error("Scheduled while barred") })
    assertTrue(gate.endBarrier(barrier))
    assertFalse(gate.endBarrier(barrier))
    assertFalse(gate.endBarrier(gate.beginBarrier()))
  }

  @Test
  fun staleFollowUpDoesNotRequestReplay() {
    val gate = BarkupQueueGate()
    val oldEpoch = checkNotNull(gate.currentEpoch())
    val barrier = gate.beginBarrier()
    assertFalse(gate.schedule(oldEpoch) { error("Scheduled while barred") })
    assertFalse(gate.endBarrier(barrier))
    assertFalse(gate.schedule(oldEpoch) { error("Scheduled after rotation") })
  }

  @Test
  fun nestedOrStaleBarrierReleaseCannotReopenScheduling() {
    val gate = BarkupQueueGate()
    val firstBarrier = gate.beginBarrier()
    assertFalse(gate.schedule(deferIfBarred = true) { error("Scheduled while barred") })
    val secondBarrier = gate.beginBarrier()

    assertFalse(gate.endBarrier(firstBarrier))

    assertEquals(null, gate.currentEpoch())
    assertFalse(gate.schedule { })

    assertTrue(gate.endBarrier(secondBarrier))
    assertFalse(gate.endBarrier(secondBarrier))
    assertTrue(gate.currentEpoch() != null)
  }
}
