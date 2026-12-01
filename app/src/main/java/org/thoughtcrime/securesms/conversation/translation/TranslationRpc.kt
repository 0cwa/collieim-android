/*
 * Copyright 2026 0cwa
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.translation

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Local retirement must not wait on a synchronous Binder call. Keep at most two stalled calls
 * and no queue of message bodies across sessions. Cancellation and close have a separate,
 * bounded queue so blocked submissions cannot prevent their own cleanup.
 */
internal object TranslationRpc {
  private const val RPC_TIMEOUT_MS = 3_000L

  private val workers = ThreadPoolExecutor(0, 2, 30, TimeUnit.SECONDS, SynchronousQueue()) { operation ->
    Thread(operation, "InlineTranslationRpc").apply { isDaemon = true }
  }

  private val cleanup = ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(4)) { operation ->
    Thread(operation, "InlineTranslationCleanup").apply { isDaemon = true }
  }

  suspend fun <T> call(
    timeoutMs: Long = RPC_TIMEOUT_MS,
    operation: (isActive: () -> Boolean) -> T?
  ): T? = withTimeoutOrNull(timeoutMs) {
    suspendCancellableCoroutine { continuation ->
      val scheduled = dispatch(workers) {
        if (!continuation.isActive) return@dispatch
        val result = binderCall { operation { continuation.isActive } }
        continuation.resume(result)
      }
      if (!scheduled) continuation.resume(null)
    }
  }

  fun finish(operation: () -> Unit) {
    dispatch(cleanup) { binderCall(operation) }
  }

  private fun dispatch(executor: Executor, operation: () -> Unit): Boolean {
    return try {
      executor.execute(operation)
      true
    } catch (_: RejectedExecutionException) {
      false
    }
  }
}
