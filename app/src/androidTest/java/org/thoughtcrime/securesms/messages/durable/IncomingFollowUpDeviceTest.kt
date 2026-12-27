/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messages.durable

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.core.models.ServiceId
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.account.AccountCatalog
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.ServiceMessageId
import org.thoughtcrime.securesms.jobmanager.incomingSnapshot
import org.thoughtcrime.securesms.jobs.PreKeysSyncJob
import org.thoughtcrime.securesms.messages.durable.proto.IncomingChain
import org.thoughtcrime.securesms.messages.durable.proto.IncomingStage
import org.thoughtcrime.securesms.util.EarlyMessageCacheEntry
import org.whispersystems.signalservice.api.crypto.EnvelopeMetadata
import org.whispersystems.signalservice.internal.push.Content
import org.whispersystems.signalservice.internal.push.Envelope
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class IncomingFollowUpDeviceTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val fixture = UUID.randomUUID()
  private val catalog = AccountCatalog.forTesting(context, fixture)

  @After
  fun cleanup() {
    File(context.noBackupFilesDir, "catalog-test-$fixture").deleteRecursively()
  }

  private fun open(account: AccountCatalog.Record, block: (SignalDatabase, IncomingFollowUpStore) -> Unit) {
    val runtime = catalog.open(account)
    try {
      runtime.withMessagesForTest { messages ->
        block(messages, IncomingFollowUpStore(messages.signalWritableDatabase))
      }
    } finally {
      runtime.drain()
    }
  }

  @Test
  fun rollbackAndReopenPreserveOnlyTheOwningAccountsCommittedWork() {
    val first = catalog.create()
    val second = catalog.create()
    val retry = IncomingFollowUp.ScheduleRetry(7)
    open(first) { messages, store ->
      assertThrows(InterruptedWrite::class.java) {
        messages.withTransaction {
          val batch = store.beginBatch()
          assertTrue(batch.accept("same-delivery"))
          batch.finish(listOf(retry))
          throw InterruptedWrite()
        }
      }
      assertNull(store.oldest())
      messages.withTransaction {
        val batch = store.beginBatch()
        assertTrue(batch.accept("same-delivery"))
        assertTrue(batch.accept("next"))
        batch.finish(listOf(retry, IncomingFollowUp.ProcessEarly))
      }
    }

    open(second) { messages, store ->
      assertNull(store.oldest())
      messages.withTransaction {
        val batch = store.beginBatch()
        assertTrue(batch.accept("same-delivery"))
        batch.finish(emptyList())
      }
    }

    open(first) { messages, store ->
      messages.withTransaction {
        val duplicate = store.beginBatch()
        assertFalse(duplicate.accept("same-delivery"))
        assertFalse(duplicate.accept("next"))
        duplicate.finish(emptyList())
      }
      val pending = checkNotNull(store.oldest())
      assertEquals(retry, pending.work)
      store.complete(pending)
    }
    open(first) { messages, store ->
      val pending = checkNotNull(store.oldest())
      assertEquals(IncomingFollowUp.ProcessEarly, pending.work)
      store.complete(pending)
      assertNull(store.oldest())
      messages.withTransaction {
        val duplicate = store.beginBatch()
        assertFalse(duplicate.accept("same-delivery"))
        duplicate.finish(emptyList())
      }
    }
  }

  @Test
  fun queueLargerThanACursorWindowReopensWithEveryByteAndOriginalOrder() {
    val account = catalog.create()
    val jobs = List(6) { index ->
      val data = ByteArray(512 * 1024 + index) { (it * 17 + index).toByte() }
      PreKeysSyncJob.create().incomingSnapshot().copy(serializedData = data.toByteString())
    }
    val work = IncomingFollowUp.Enqueue(IncomingChain(listOf(IncomingStage(jobs))))
    open(account) { messages, store ->
      messages.withTransaction {
        val batch = store.beginBatch()
        assertTrue(batch.accept("large-delivery"))
        batch.finish(listOf(work))
      }
    }
    open(account) { _, store ->
      val pending = checkNotNull(store.oldest())
      assertEquals(work, pending.work)
      store.complete(pending)
      assertNull(store.oldest())
    }
  }

  @Test
  fun persistentEarlyMessagesSurviveReopenAndRestoreOnRollbackAcrossAccounts() {
    val first = catalog.create()
    val second = catalog.create()
    val sender = RecipientId.from(42L)
    val src = ServiceId.ACI.from(UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"))
    val dst = ServiceId.ACI.from(UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"))
    val entry = EarlyMessageCacheEntry(
      envelope = Envelope(
        type = Envelope.Type.DOUBLE_RATCHET,
        sourceServiceId = src.toString(),
        sourceDeviceId = 1,
        clientTimestamp = 999L,
        content = "early-payload".encodeToByteArray().toByteString(),
      ),
      content = Content(),
      metadata = EnvelopeMetadata(src, null, 1, true, null, dst, 2),
      serverDeliveredTimestamp = 1_005L,
    )

    open(first) { messages, _ ->
      val cache = PersistentEarlyMessageCache(IncomingEarlyMessages(messages.signalWritableDatabase, 100, 5L * 1024 * 1024))
      cache.store(sender, 999L, entry)
    }
    open(second) { messages, _ ->
      val cache = PersistentEarlyMessageCache(IncomingEarlyMessages(messages.signalWritableDatabase, 100, 5L * 1024 * 1024))
      assertTrue(cache.allReferencedIds.isEmpty())
    }
    open(first) { messages, _ ->
      val cache = PersistentEarlyMessageCache(IncomingEarlyMessages(messages.signalWritableDatabase, 100, 5L * 1024 * 1024))
      assertEquals(setOf(ServiceMessageId(sender, 999L)), cache.allReferencedIds)
      assertThrows(InterruptedWrite::class.java) {
        cache.consume(sender, 999L) { throw InterruptedWrite() }
      }
      var seen: List<EarlyMessageCacheEntry>? = null
      cache.consume(sender, 999L) { seen = it }
      assertEquals(1, seen?.size)
      assertEquals(entry.envelope, seen?.single()?.envelope)
      assertTrue(cache.allReferencedIds.isEmpty())
    }
  }

  private class InterruptedWrite : RuntimeException()
}
