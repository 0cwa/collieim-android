/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messages.durable

import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobmanager.impl.MasterSecretConstraint
import org.thoughtcrime.securesms.jobmanager.incomingSnapshot
import org.thoughtcrime.securesms.jobs.PreKeysSyncJob
import org.thoughtcrime.securesms.jobs.SendDeliveryReceiptJob
import org.thoughtcrime.securesms.jobs.protos.GroupCallPeekJobData
import org.thoughtcrime.securesms.messages.durable.proto.IncomingChain
import org.thoughtcrime.securesms.messages.durable.proto.IncomingJob
import org.thoughtcrime.securesms.messages.durable.proto.IncomingStage
import org.thoughtcrime.securesms.messages.durable.proto.IncomingWork

class IncomingFollowUpCodecTest {

  private fun validJob(id: String = "job-1", factoryKey: String = PreKeysSyncJob.KEY) = IncomingJob(
    id = id,
    factoryKey = factoryKey,
    queueKey = "queue-1",
    createTime = 1_000L,
    maxAttempts = 3,
    lifespan = Job.Parameters.IMMORTAL,
    serializedData = byteArrayOf(1, 2, 3).toByteString(),
    constraints = listOf(MasterSecretConstraint.KEY),
    maxInstancesForFactory = 1,
    maxInstancesForQueue = Job.Parameters.UNLIMITED,
    globalPriority = 0,
    queuePriority = 0,
    initialDelay = 0L,
  )

  @Test
  fun roundTripsEveryOperationVariant() {
    val chain = IncomingFollowUp.Enqueue(
      IncomingChain(
        stages = listOf(
          IncomingStage(listOf(validJob("j1", PreKeysSyncJob.KEY))),
          IncomingStage(listOf(validJob("j2", SendDeliveryReceiptJob.KEY))),
        ),
      ),
    )
    val peek = IncomingFollowUp.RefreshGroupCall(
      GroupCallPeekJobData(groupRecipientId = 10L, senderRecipientId = 20L, serverTimestamp = 300L),
    )
    val retry = IncomingFollowUp.ScheduleRetry(42L)
    val early = IncomingFollowUp.ProcessEarly

    for (op in listOf(chain, peek, retry, early)) {
      val encoded = IncomingFollowUpCodec.encode(op)
      assertEquals(op, IncomingFollowUpCodec.decode(encoded))
    }
  }

  @Test
  fun rejectsUnknownVersionsMalformedPayloadsAndUnsupportedJobs() {
    // Unknown version
    assertThrows(IllegalArgumentException::class.java) {
      IncomingFollowUpCodec.decode(IncomingWork(version = 2, processEarly = true).encode())
    }
    // Empty operation oneof
    assertThrows(IllegalArgumentException::class.java) {
      IncomingFollowUpCodec.decode(IncomingWork(version = 1).encode())
    }
    // processEarly = false
    assertThrows(IllegalArgumentException::class.java) {
      IncomingFollowUpCodec.decode(IncomingWork(version = 1, processEarly = false).encode())
    }
    // Non-positive retry receipt ID
    assertThrows(IllegalArgumentException::class.java) {
      IncomingFollowUpCodec.encode(IncomingFollowUp.ScheduleRetry(0L))
    }
    // Unsupported factory key
    assertThrows(IllegalArgumentException::class.java) {
      IncomingFollowUpCodec.encode(
        IncomingFollowUp.Enqueue(IncomingChain(listOf(IncomingStage(listOf(validJob(factoryKey = "UnsupportedJob")))))),
      )
    }
    // Missing MasterSecretConstraint
    assertThrows(IllegalArgumentException::class.java) {
      IncomingFollowUpCodec.encode(
        IncomingFollowUp.Enqueue(IncomingChain(listOf(IncomingStage(listOf(validJob().copy(constraints = emptyList())))))),
      )
    }
    // Duplicate job ID across stages
    assertThrows(IllegalArgumentException::class.java) {
      IncomingFollowUpCodec.encode(
        IncomingFollowUp.Enqueue(
          IncomingChain(
            listOf(
              IncomingStage(listOf(validJob("dup"))),
              IncomingStage(listOf(validJob("dup"))),
            ),
          ),
        ),
      )
    }
    // Empty stages or empty bytes
    assertThrows(IllegalArgumentException::class.java) {
      IncomingFollowUpCodec.encode(IncomingFollowUp.Enqueue(IncomingChain(emptyList())))
    }
    assertThrows(IllegalArgumentException::class.java) {
      IncomingFollowUpCodec.decode(ByteArray(0))
    }
  }

  @Test
  fun incomingSnapshotRejectsMemoryOnlyJobs() {
    val memoryOnly = object : Job(Job.Parameters.Builder().setMemoryOnly(true).build()) {
      override fun serialize(): ByteArray = ByteArray(0)
      override fun getFactoryKey(): String = PreKeysSyncJob.KEY
      override fun run(): Result = Result.success()
      override fun onFailure() = Unit
    }
    assertThrows(IllegalArgumentException::class.java) {
      memoryOnly.incomingSnapshot()
    }
  }
}
