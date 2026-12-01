/*
 * Copyright 2026 0cwa
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.translation

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Local retirement must not wait on a synchronous Binder call. Keep at most two stalled calls
 * and no queue of message bodies across sessions. A second slot can cancel or close the first.
 */
internal object TranslationRpc {
  private const val RPC_TIMEOUT_MS = 3_000L

  private val workers = ThreadPoolExecutor(0, 2, 30, TimeUnit.SECONDS, SynchronousQueue()) { operation ->
    Thread(operation, "InlineTranslationRpc").apply { isDaemon = true }
  }

  suspend fun <T> call(
    timeoutMs: Long = RPC_TIMEOUT_MS,
    onUndelivered: (T) -> Unit = {},
    operation: (isActive: () -> Boolean) -> T?
  ): T? = withTimeoutOrNull(timeoutMs) {
    suspendCancellableCoroutine { continuation ->
      val scheduled = dispatch {
        if (!continuation.isActive) return@dispatch
        val result = binderCall { operation { continuation.isActive } }
        continuation.resume(result) { _, undelivered, _ ->
          if (undelivered != null) onUndelivered(undelivered)
        }
      }
      if (!scheduled) continuation.resume(null)
    }
  }

  fun finish(operation: () -> Unit) {
    dispatch { binderCall(operation) }
  }

  private fun dispatch(operation: () -> Unit): Boolean {
    return try {
      workers.execute(operation)
      true
    } catch (_: RejectedExecutionException) {
      false
    }
  }
}
