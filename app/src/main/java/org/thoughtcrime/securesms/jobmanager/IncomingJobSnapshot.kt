/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.jobmanager

import okio.ByteString.Companion.toByteString
import org.thoughtcrime.securesms.messages.durable.proto.IncomingJob

/** Capture original scheduling decisions while the incoming message transaction is open. */
internal fun Job.incomingSnapshot(): IncomingJob {
  val p = parameters
  require(!p.isMemoryOnly && runAttempt == 0 && inputData == null) { "Expected a new persistent job" }
  return IncomingJob(
    id = id,
    factoryKey = factoryKey,
    queueKey = p.queue,
    createTime = p.createTime,
    maxAttempts = p.maxAttempts,
    lifespan = p.lifespan,
    serializedData = checkNotNull(serialize()).toByteString(),
    constraints = p.constraintKeys,
    maxInstancesForFactory = p.maxInstancesForFactory,
    maxInstancesForQueue = p.maxInstancesForQueue,
    globalPriority = p.globalPriority,
    queuePriority = p.queuePriority,
    initialDelay = p.initialDelay,
  )
}
