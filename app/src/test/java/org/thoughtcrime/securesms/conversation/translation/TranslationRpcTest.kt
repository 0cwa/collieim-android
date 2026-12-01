/*
 * Copyright 2026 0cwa
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.translation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.CountDownLatch

class TranslationRpcTest {
  @Test
  fun aBlockedCallReleasesLocalRequestSerializationAtTheDeadline() = runBlocking {
    val blocked = CountDownLatch(1)
    val started = CompletableDeferred<Unit>()
    val lock = Mutex()
    val inFlight = async {
      lock.withLock {
        TranslationRpc.call(timeoutMs = 1_000L) {
          started.complete(Unit)
          blocked.await()
          "too late"
        }
      }
    }

    try {
      withTimeout(3_000L) { started.await() }
      assertNull(withTimeout(3_000L) { inFlight.await() })
      assertEquals(1L, blocked.count)
      assertEquals("next request", withTimeout(500L) { lock.withLock { "next request" } })
    } finally {
      blocked.countDown()
    }
  }

  @Test
  fun cancellationReportsALateSessionTokenForCleanup() = runBlocking {
    val release = CountDownLatch(1)
    val started = CompletableDeferred<Unit>()
    val abandoned = CompletableDeferred<String>()

    val inFlight = async {
      TranslationRpc.call<String>(onUndelivered = { abandoned.complete(it) }) {
        started.complete(Unit)
        release.await()
        "late-session-token"
      }
    }

    try {
      withTimeout(3_000L) { started.await() }
      withTimeout(500L) { inFlight.cancelAndJoin() }
      assertEquals(1L, release.count)
    } finally {
      release.countDown()
    }

    assertEquals("late-session-token", withTimeout(3_000L) { abandoned.await() })
  }
}
