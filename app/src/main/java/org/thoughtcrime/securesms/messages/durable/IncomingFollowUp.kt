/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messages.durable

import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobmanager.impl.MasterSecretConstraint
import org.thoughtcrime.securesms.jobmanager.incomingSnapshot
import org.thoughtcrime.securesms.jobs.AutomaticSessionResetJob
import org.thoughtcrime.securesms.jobs.PreKeysSyncJob
import org.thoughtcrime.securesms.jobs.PushProcessMessageErrorJob
import org.thoughtcrime.securesms.jobs.PushProcessMessageJob
import org.thoughtcrime.securesms.jobs.RequestGroupV2InfoJob
import org.thoughtcrime.securesms.jobs.SendDeliveryReceiptJob
import org.thoughtcrime.securesms.jobs.SendRetryReceiptJob
import org.thoughtcrime.securesms.jobs.protos.GroupCallPeekJobData
import org.thoughtcrime.securesms.messages.durable.proto.IncomingChain
import org.thoughtcrime.securesms.messages.durable.proto.IncomingStage
import org.thoughtcrime.securesms.messages.durable.proto.IncomingWork

/** An operation is either recoverable in its entirety or aborts the message transaction. */
internal sealed interface IncomingFollowUp {
  data class Enqueue(val chain: IncomingChain) : IncomingFollowUp {
    constructor(stages: List<List<Job>>) : this(IncomingChain(stages.map { stage -> IncomingStage(stage.map { it.incomingSnapshot() }) }))
  }

  data class RefreshGroupCall(val data: GroupCallPeekJobData) : IncomingFollowUp
  data class ScheduleRetry(val receiptId: Long) : IncomingFollowUp
  data object ProcessEarly : IncomingFollowUp
}

internal object IncomingFollowUpCodec {
  private const val VERSION = 1
  const val MAX_BYTES = 8 * 1024 * 1024

  private val factories = setOf(
    AutomaticSessionResetJob.KEY,
    PreKeysSyncJob.KEY,
    SendRetryReceiptJob.KEY,
    PushProcessMessageJob.KEY,
    RequestGroupV2InfoJob.KEY,
    PushProcessMessageErrorJob.KEY,
    SendDeliveryReceiptJob.KEY,
  )

  fun encode(operation: IncomingFollowUp): ByteArray {
    val work = when (operation) {
      is IncomingFollowUp.Enqueue -> IncomingWork(version = VERSION, enqueue = operation.chain)
      is IncomingFollowUp.RefreshGroupCall -> IncomingWork(version = VERSION, groupPeek = operation.data.encodeByteString())
      is IncomingFollowUp.ScheduleRetry -> IncomingWork(version = VERSION, scheduleRetry = operation.receiptId)
      IncomingFollowUp.ProcessEarly -> IncomingWork(version = VERSION, processEarly = true)
    }
    validate(work)
    require(IncomingWork.ADAPTER.encodedSize(work) in 1..MAX_BYTES)
    return work.encode()
  }

  fun decode(bytes: ByteArray): IncomingFollowUp {
    require(bytes.size in 1..MAX_BYTES)
    val work = IncomingWork.ADAPTER.decode(bytes)
    validate(work)
    work.enqueue?.let { return IncomingFollowUp.Enqueue(it) }
    work.groupPeek?.let { return IncomingFollowUp.RefreshGroupCall(GroupCallPeekJobData.ADAPTER.decode(it)) }
    work.scheduleRetry?.let { return IncomingFollowUp.ScheduleRetry(it) }
    require(work.processEarly == true)
    return IncomingFollowUp.ProcessEarly
  }

  private fun validate(work: IncomingWork) {
    require(work.version == VERSION && work.unknownFields.size == 0)
    require(listOfNotNull(work.enqueue, work.groupPeek, work.scheduleRetry, work.processEarly).size == 1)
    work.scheduleRetry?.let { require(it > 0) }
    work.processEarly?.let { require(it) }
    work.groupPeek?.let { bytes ->
      require(bytes.size in 1..MAX_BYTES)
      val decoded = GroupCallPeekJobData.ADAPTER.decode(bytes)
      require(decoded.unknownFields.size == 0)
    }
    work.enqueue?.let { chain ->
      require(chain.unknownFields.size == 0 && chain.stages.size in 1..32)
      val ids = mutableSetOf<String>()
      for (stage in chain.stages) {
        require(stage.unknownFields.size == 0 && stage.jobs.size in 1..256)
        for (job in stage.jobs) {
          require(job.unknownFields.size == 0 && job.factoryKey in factories)
          require(job.id.isNotBlank() && ids.add(job.id))
          require(job.constraints.contains(MasterSecretConstraint.KEY))
          require(job.createTime >= 0 && job.initialDelay >= 0)
          require(job.lifespan >= 0 || job.lifespan == Job.Parameters.IMMORTAL)
          require(listOf(job.maxAttempts, job.maxInstancesForFactory, job.maxInstancesForQueue).all { it > 0 || it == Job.Parameters.UNLIMITED })
        }
      }
    }
  }
}
