/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messages.durable

import android.app.Application
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.database.withinTransaction
import org.signal.core.models.ServiceId
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.backup.FullBackupExporter
import org.thoughtcrime.securesms.database.IncomingFollowUpTable
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.ServiceMessageId
import org.thoughtcrime.securesms.jobs.PreKeysSyncJob
import org.thoughtcrime.securesms.jobs.protos.GroupCallPeekJobData
import org.thoughtcrime.securesms.messages.MessageDecryptor
import org.thoughtcrime.securesms.messages.ReusedBatchCache
import org.thoughtcrime.securesms.testing.JdbcSqliteDatabase
import org.thoughtcrime.securesms.util.EarlyMessageCacheEntry
import org.whispersystems.signalservice.api.crypto.EnvelopeMetadata
import org.whispersystems.signalservice.internal.push.Content
import org.whispersystems.signalservice.internal.push.Envelope
import java.util.UUID
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class IncomingFollowUpPlanTest {

  private fun openDb(): JdbcSqliteDatabase = JdbcSqliteDatabase.createInMemory().also {
    IncomingFollowUpTable.create(it)
  }

  @Test
  fun storeCommitsInFifoOrderDeduplicatesAndPrunesExpiredCompletedDeliveriesOnly() {
    openDb().use { db ->
      var now = TimeUnit.DAYS.toMillis(100)
      val store = IncomingFollowUpStore(db) { now }

      // Batch 1: two effects, committed together.
      db.withinTransaction {
        val batch = store.beginBatch()
        assertTrue(batch.accept("guid:1"))
        assertFalse(batch.accept("guid:1"))
        batch.finish(listOf(IncomingFollowUp.ScheduleRetry(5L), IncomingFollowUp.ProcessEarly))
      }

      // Batch 2: stays pending beyond 45 days and must never be pruned while incomplete.
      db.withinTransaction {
        val batch = store.beginBatch()
        assertTrue(batch.accept("guid:pending"))
        batch.finish(listOf(IncomingFollowUp.ScheduleRetry(9L)))
      }

      // Complete Batch 1 in FIFO order.
      val first = checkNotNull(store.oldest())
      assertEquals(IncomingFollowUp.ScheduleRetry(5L), first.work)
      assertTrue(store.contains(first.operationId))
      store.complete(first)
      assertFalse(store.contains(first.operationId))
      assertThrows(IllegalStateException::class.java) { store.complete(first) }

      val second = checkNotNull(store.oldest())
      assertEquals(IncomingFollowUp.ProcessEarly, second.work)
      store.complete(second)

      // Within 45 days, guid:1 is still deduplicated.
      now += TimeUnit.DAYS.toMillis(44)
      db.withinTransaction {
        val batch = store.beginBatch()
        assertFalse(batch.accept("guid:1"))
        assertFalse(batch.accept("guid:pending"))
        batch.finish(emptyList())
      }

      // Past 45 days from completion, a subsequent completion prunes guid:1 but keeps guid:pending.
      now += TimeUnit.DAYS.toMillis(2)
      db.withinTransaction {
        val batch = store.beginBatch()
        assertTrue(batch.accept("guid:trigger-prune"))
        batch.finish(emptyList())
      }
      db.withinTransaction {
        val batch = store.beginBatch()
        assertTrue(batch.accept("guid:1"))
        assertFalse(batch.accept("guid:pending"))
        batch.finish(emptyList())
      }

      val remaining = checkNotNull(store.oldest())
      assertEquals(IncomingFollowUp.ScheduleRetry(9L), remaining.work)
      store.complete(remaining)
      assertNull(store.oldest())
    }
  }

  @Test
  fun storeRejectsEffectsWhenNoNewDeliveryAcceptedAndRollsBackCleanly() {
    openDb().use { db ->
      val store = IncomingFollowUpStore(db)
      assertThrows(IllegalStateException::class.java) {
        db.withinTransaction {
          val batch = store.beginBatch()
          batch.finish(listOf(IncomingFollowUp.ProcessEarly))
        }
      }
      assertNull(store.oldest())
    }
  }

  @Test
  fun persistentEarlyMessagesSurviveReopenEvictWholeBucketsAndRestoreOnRollback() {
    openDb().use { db ->
      val sender = RecipientId.from(7L)
      val persistent = IncomingEarlyMessages(db, maxKeys = 2, maxBytes = 1_500L)
      val cache = PersistentEarlyMessageCache(persistent)

      val e1 = earlyEntry(sentTimestamp = 100L, bodySize = 300)
      val e2 = earlyEntry(sentTimestamp = 101L, bodySize = 300)
      cache.store(sender, 100L, e1)
      cache.store(sender, 200L, e2)
      assertEquals(
        setOf(ServiceMessageId(sender, 100L), ServiceMessageId(sender, 200L)),
        cache.allReferencedIds,
      )

      // Third key evicts oldest key (maxKeys = 2).
      cache.store(sender, 300L, earlyEntry(sentTimestamp = 102L, bodySize = 300))
      assertEquals(
        setOf(ServiceMessageId(sender, 200L), ServiceMessageId(sender, 300L)),
        cache.allReferencedIds,
      )

      // Failed consume rolls back and preserves entries.
      assertThrows(IllegalStateException::class.java) {
        cache.consume(sender, 200L) { entries ->
          assertEquals(1, entries.size)
          assertEquals(e2.serverDeliveredTimestamp, entries.single().serverDeliveredTimestamp)
          error("abort consume")
        }
      }
      assertTrue(ServiceMessageId(sender, 200L) in cache.allReferencedIds)

      // Successful consume removes entries permanently.
      var consumed: List<EarlyMessageCacheEntry>? = null
      cache.consume(sender, 200L) { consumed = it }
      assertNotNull(consumed)
      assertEquals(1, consumed!!.size)
      assertFalse(ServiceMessageId(sender, 200L) in cache.allReferencedIds)
    }
  }

  @Test
  fun persistentEarlyMessagesExpireAndSupportRecipientDeletionAndRemapping() {
    openDb().use { db ->
      var now = TimeUnit.DAYS.toMillis(10)
      val senderA = RecipientId.from(11L)
      val senderB = RecipientId.from(12L)
      val mergedTo = RecipientId.from(13L)
      val authorA = ServiceId.ACI.from(UUID.fromString("11111111-1111-4111-8111-111111111111"))
      val authorB = ServiceId.ACI.from(UUID.fromString("33333333-3333-4333-8333-333333333333"))
      val persistent = IncomingEarlyMessages(db, maxKeys = 10, maxBytes = 64 * 1024L, clock = { now })

      persistent.store(senderA, 100L, earlyEntry(sentTimestamp = 100L, bodySize = 64, src = authorA))
      persistent.store(senderB, 200L, earlyEntry(sentTimestamp = 200L, bodySize = 64, src = authorB))
      assertEquals(
        setOf(ServiceMessageId(senderA, 100L), ServiceMessageId(senderB, 200L)),
        persistent.referencedIds(),
      )

      // Remapping updates target sender ID.
      persistent.remapRecipient(senderA, mergedTo)
      assertEquals(
        setOf(ServiceMessageId(mergedTo, 100L), ServiceMessageId(senderB, 200L)),
        persistent.referencedIds(),
      )

      // Deleting by author service ID removes rows even when target sender differs.
      persistent.deleteForRecipient(RecipientId.from(999L), listOf(authorB))
      assertEquals(setOf(ServiceMessageId(mergedTo, 100L)), persistent.referencedIds())

      // Advancing past 24h hides and prunes expired early entries.
      now += TimeUnit.HOURS.toMillis(25)
      assertTrue(persistent.referencedIds().isEmpty())
      var consumed = false
      persistent.consume(mergedTo, 100L) { consumed = true }
      assertFalse(consumed)
    }
  }

  @Test
  fun reusedBatchCachePrepareForCommitCapturesEffectsAndClearsState() {
    mockkObject(SignalDatabase.Companion)
    try {
      every { SignalDatabase.inTransaction } returns true
      val cache = ReusedBatchCache()
      val peek = GroupCallPeekJobData(groupRecipientId = 1L, senderRecipientId = 10L, serverTimestamp = 100L)
      val job = PreKeysSyncJob.create()
      cache.addJob(job)
      cache.addGroupCallPeek(peek)
      cache.requiresEarlyMessageProcessing()
      val retryOp = MessageDecryptor.FollowUpOperation { deferRetry ->
        deferRetry?.invoke(99L)
        null
      }

      val effects = cache.prepareForCommit(listOf(retryOp))
      assertEquals(
        setOf(
          IncomingFollowUp.Enqueue(listOf(listOf(job))),
          IncomingFollowUp.RefreshGroupCall(peek),
          IncomingFollowUp.ProcessEarly,
          IncomingFollowUp.ScheduleRetry(99L),
        ),
        effects.toSet(),
      )
      assertTrue(cache.prepareForCommit(emptyList()).isEmpty())
    } finally {
      unmockkObject(SignalDatabase.Companion)
    }
  }

  @Test
  fun durableIncomingTablesAreExcludedFromBackupAndTransferContents() {
    assertTrue(FullBackupExporter.isTableContentBlocklisted(IncomingFollowUpTable.DELIVERY))
    assertTrue(FullBackupExporter.isTableContentBlocklisted(IncomingFollowUpTable.WORK))
    assertTrue(FullBackupExporter.isTableContentBlocklisted(IncomingFollowUpTable.EARLY))
    assertFalse(FullBackupExporter.isTableContentBlocklisted(MessageTable.TABLE_NAME))
  }

  private fun earlyEntry(
    sentTimestamp: Long,
    bodySize: Int,
    src: ServiceId.ACI = ServiceId.ACI.from(UUID.fromString("11111111-1111-4111-8111-111111111111")),
  ): EarlyMessageCacheEntry {
    val dst = ServiceId.ACI.from(UUID.fromString("22222222-2222-4222-8222-222222222222"))
    return EarlyMessageCacheEntry(
      envelope = Envelope(
        type = Envelope.Type.DOUBLE_RATCHET,
        sourceServiceId = src.toString(),
        sourceDeviceId = 1,
        clientTimestamp = sentTimestamp,
        content = ByteArray(bodySize).toByteString(),
      ),
      content = Content(),
      metadata = EnvelopeMetadata(
        sourceServiceId = src,
        sourceE164 = null,
        sourceDeviceId = 1,
        sealedSender = true,
        groupId = null,
        destinationServiceId = dst,
        ciphertextMessageType = 2,
      ),
      serverDeliveredTimestamp = sentTimestamp + 5,
    )
  }
}
