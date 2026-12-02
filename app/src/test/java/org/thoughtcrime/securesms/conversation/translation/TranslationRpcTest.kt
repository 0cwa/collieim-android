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
import org.junit.Assert.assertTrue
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
  fun cancellationClosesATokenThatTheWorkerHasNotYetReturned() = runBlocking {
    val release = CountDownLatch(1)
    val started = CompletableDeferred<Unit>()
    val abandoned = CompletableDeferred<String>()

    val inFlight = async {
      UnclaimedSessionToken { abandoned.complete(it) }.use { unclaimed ->
        TranslationRpc.call(timeoutMs = 30_000L) {
          started.complete(Unit)
          release.await()
          "late-session-token".also(unclaimed::offer)
        }
      }
    }

    try {
      withTimeout(15_000L) { started.await() }
      withTimeout(5_000L) { inFlight.cancelAndJoin() }
      assertEquals(1L, release.count)
    } finally {
      release.countDown()
    }

    assertEquals("late-session-token", withTimeout(15_000L) { abandoned.await() })
  }

  @Test
  fun timeoutClosesAnOfferedTokenBeforeTheCallerCanClaimIt() = runBlocking {
    val release = CountDownLatch(1)
    val offered = CompletableDeferred<Unit>()
    val abandoned = CompletableDeferred<String>()
    val inFlight = async {
      UnclaimedSessionToken { abandoned.complete(it) }.use { unclaimed ->
        TranslationRpc.call(timeoutMs = 1_000L) {
          unclaimed.offer("already-offered-token")
          offered.complete(Unit)
          release.await()
          "already-offered-token"
        }
      }
    }

    try {
      withTimeout(3_000L) { offered.await() }
      assertNull(withTimeout(3_000L) { inFlight.await() })
      assertEquals("already-offered-token", withTimeout(3_000L) { abandoned.await() })
    } finally {
      release.countDown()
    }
  }

  @Test
  fun cleanupCanRunWhileBothCallWorkersAreBlocked() = runBlocking {
    val release = CountDownLatch(1)
    val started = List(2) { CompletableDeferred<Unit>() }
    val calls = started.map { worker ->
      async {
        TranslationRpc.call {
          worker.complete(Unit)
          release.await()
          Unit
        }
      }
    }

    try {
      withTimeout(3_000L) { started.forEach { it.await() } }
      val cleaned = CompletableDeferred<Unit>()
      TranslationRpc.finish { cleaned.complete(Unit) }
      withTimeout(500L) { cleaned.await() }
      assertEquals(1L, release.count)
    } finally {
      release.countDown()
    }

    withTimeout(3_000L) { calls.forEach { it.await() } }
  }

  @Test
  fun successfulClaimTransfersCleanupToTheSession() {
    val abandoned = mutableListOf<String>()
    UnclaimedSessionToken { abandoned.add(it) }.use { unclaimed ->
      unclaimed.offer("claimed-session-token")
      assertTrue(unclaimed.claim("claimed-session-token"))
    }
    assertTrue(abandoned.isEmpty())
  }
}
