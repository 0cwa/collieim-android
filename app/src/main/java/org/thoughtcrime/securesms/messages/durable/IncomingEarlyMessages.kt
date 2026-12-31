/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messages.durable

import android.app.Application
import androidx.sqlite.db.SupportSQLiteDatabase
import okio.ByteString.Companion.toByteString
import org.signal.core.database.withinTransaction
import org.signal.core.models.ServiceId
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.mebiBytes
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.thoughtcrime.securesms.database.IncomingFollowUpTable.EARLY
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.ServiceMessageId
import org.thoughtcrime.securesms.util.EarlyMessageCache
import org.thoughtcrime.securesms.util.EarlyMessageCacheEntry
import org.whispersystems.signalservice.api.crypto.EnvelopeMetadata
import org.whispersystems.signalservice.api.crypto.protos.CompleteMessage
import org.whispersystems.signalservice.internal.push.Content
import org.whispersystems.signalservice.internal.push.Envelope
import java.util.concurrent.TimeUnit
import org.whispersystems.signalservice.api.crypto.protos.EnvelopeMetadata as EnvelopeMetadataProto

/** The payload must survive exactly as long as the committed dependency (capped by age, key count,
 * and total bytes). All reads and consumptions are scoped to one account's encrypted message database. */
internal class IncomingEarlyMessages(
  private val dbProvider: () -> SupportSQLiteDatabase,
  private val maxKeys: Int,
  private val maxBytes: Long,
  private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
  private val clock: () -> Long = { System.currentTimeMillis() },
) {
  constructor(
    db: SupportSQLiteDatabase,
    maxKeys: Int,
    maxBytes: Long,
    maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
    clock: () -> Long = { System.currentTimeMillis() },
  ) : this({ db }, maxKeys, maxBytes, maxAgeMs, clock)

  companion object {
    val DEFAULT_MAX_AGE_MS: Long = TimeUnit.HOURS.toMillis(24)
  }

  private fun cutoff(now: Long): Long = (now - maxAgeMs).coerceAtLeast(0L)

  fun referencedIds(): Set<ServiceMessageId> {
    val db = dbProvider()
    val minStoredAt = cutoff(clock())
    return db.query(
      "SELECT sender, sent_at FROM $EARLY WHERE stored_at >= ? GROUP BY sender, sent_at ORDER BY MAX(ordinal)",
      arrayOf(minStoredAt),
    ).use { cursor ->
      buildSet {
        while (cursor.moveToNext()) add(ServiceMessageId(RecipientId.from(cursor.getLong(0)), cursor.getLong(1)))
      }
    }
  }

  fun store(sender: RecipientId, timestamp: Long, entry: EarlyMessageCacheEntry) {
    val bytes = entry.toCompleteMessage().encode()
    require(bytes.size in 1..IncomingFollowUpCodec.MAX_BYTES)
    val db = dbProvider()
    val now = clock()
    val minStoredAt = cutoff(now)
    db.withinTransaction {
      if (minStoredAt > 0L) {
        db.execSQL("DELETE FROM $EARLY WHERE stored_at < ?", arrayOf(minStoredAt))
      }
      db.execSQL(
        "INSERT INTO $EARLY (sender, sent_at, stored_at, author_service_id, message) VALUES (?, ?, ?, ?, ?)",
        arrayOf(sender.toLong(), timestamp, now, entry.metadata.sourceServiceId.toString(), bytes),
      )
      // Match the in-memory cache's bucket eviction order. Do not lose other entries
      // by deleting half a bucket when an update takes it over the byte limit.
      val obsolete = mutableListOf<Pair<Long, Long>>()
      db.query(
        "SELECT sender, sent_at, SUM(length(message)) FROM $EARLY GROUP BY sender, sent_at ORDER BY MAX(ordinal) DESC",
      ).use { cursor ->
        var size = 0L
        while (cursor.moveToNext()) {
          size += cursor.getLong(2)
          if (cursor.position >= maxKeys || size > maxBytes) obsolete += cursor.getLong(0) to cursor.getLong(1)
        }
      }
      for ((oldSender, time) in obsolete) delete(db, oldSender, time)
    }
  }

  fun consume(sender: RecipientId, timestamp: Long, process: (List<EarlyMessageCacheEntry>) -> Unit) {
    val db = dbProvider()
    val minStoredAt = cutoff(clock())
    db.withinTransaction {
      if (minStoredAt > 0L) {
        db.execSQL("DELETE FROM $EARLY WHERE stored_at < ?", arrayOf(minStoredAt))
      }
      val entries = db.query(
        "SELECT ordinal, length(message) FROM $EARLY WHERE sender = ? AND sent_at = ? ORDER BY ordinal",
        arrayOf(sender.toLong(), timestamp),
      ).use { cursor ->
        buildList {
          while (cursor.moveToNext()) {
            val payload = IncomingPayload.EARLY.read(db, cursor.getLong(0), cursor.getLong(1))
            add(CompleteMessage.ADAPTER.decode(payload).toEarlyMessageCacheEntry())
          }
        }
      }
      if (entries.isNotEmpty()) {
        // Delete before the callback to avoid recursion. Rollback restores the exact set.
        delete(db, sender.toLong(), timestamp)
        process(entries)
      }
    }
  }

  /** Erase all cached early entries referencing [recipientId] as target sender or authored by [serviceIds]. */
  fun deleteForRecipient(recipientId: RecipientId, serviceIds: Collection<ServiceId> = emptyList()) {
    val db = dbProvider()
    db.withinTransaction {
      db.execSQL("DELETE FROM $EARLY WHERE sender = ?", arrayOf(recipientId.toLong()))
      for (serviceId in serviceIds) {
        db.execSQL("DELETE FROM $EARLY WHERE author_service_id = ?", arrayOf(serviceId.toString()))
      }
    }
  }

  /** Update target recipient ID after a recipient merge. */
  fun remapRecipient(fromId: RecipientId, toId: RecipientId) {
    val db = dbProvider()
    db.withinTransaction {
      db.execSQL("UPDATE $EARLY SET sender = ? WHERE sender = ?", arrayOf(toId.toLong(), fromId.toLong()))
    }
  }

  private fun delete(db: SupportSQLiteDatabase, sender: Long, timestamp: Long) {
    db.execSQL("DELETE FROM $EARLY WHERE sender = ? AND sent_at = ?", arrayOf(sender, timestamp))
  }
}

/** Persistent [EarlyMessageCache] implementation backed by an account's encrypted message database. */
internal class PersistentEarlyMessageCache(
  private val persistent: IncomingEarlyMessages,
) : EarlyMessageCache() {

  override val allReferencedIds: Set<ServiceMessageId>
    get() = persistent.referencedIds()

  override fun store(targetSender: RecipientId, targetSentTimestamp: Long, cacheEntry: EarlyMessageCacheEntry) {
    persistent.store(targetSender, targetSentTimestamp, cacheEntry)
  }

  override fun consume(sender: RecipientId, sentTimestamp: Long, process: (List<EarlyMessageCacheEntry>) -> Unit) {
    persistent.consume(sender, sentTimestamp, process)
  }

  override fun retrieve(sender: RecipientId, sentTimestamp: Long): List<EarlyMessageCacheEntry>? {
    error("PersistentEarlyMessageCache requires transactional consume()")
  }

  companion object {
    private const val MAX_KEYS = 100
    private val DEFAULT_MAX_BYTES = 5.mebiBytes.inWholeBytes

    fun forApplication(context: Application): EarlyMessageCache {
      val owner = SignalDatabase.incomingOwner(context) ?: return EarlyMessageCache()
      return PersistentEarlyMessageCache(IncomingEarlyMessages({ owner.signalWritableDatabase }, MAX_KEYS, DEFAULT_MAX_BYTES))
    }
  }
}

private fun EarlyMessageCacheEntry.toCompleteMessage(): CompleteMessage = CompleteMessage(
  envelope = envelope.encodeByteString(),
  content = content.encodeByteString(),
  metadata = EnvelopeMetadataProto(
    sourceServiceId = metadata.sourceServiceId.toByteArray().toByteString(),
    sourceE164 = metadata.sourceE164,
    sourceDeviceId = metadata.sourceDeviceId,
    sealedSender = metadata.sealedSender,
    groupId = metadata.groupId?.toByteString(),
    destinationServiceId = metadata.destinationServiceId.toByteArray().toByteString(),
    ciphertextMessageType = metadata.ciphertextMessageType,
  ),
  serverDeliveredTimestamp = serverDeliveredTimestamp,
)

private fun CompleteMessage.toEarlyMessageCacheEntry(): EarlyMessageCacheEntry = EarlyMessageCacheEntry(
  envelope = Envelope.ADAPTER.decode(envelope),
  content = Content.ADAPTER.decode(content),
  metadata = EnvelopeMetadata(
    sourceServiceId = ServiceId.parseOrThrow(metadata.sourceServiceId.toByteArray()),
    sourceE164 = metadata.sourceE164,
    sourceDeviceId = metadata.sourceDeviceId,
    sealedSender = metadata.sealedSender,
    groupId = metadata.groupId?.toByteArray(),
    destinationServiceId = ServiceId.parseOrThrow(metadata.destinationServiceId.toByteArray()),
    ciphertextMessageType = metadata.ciphertextMessageType ?: CiphertextMessage.WHISPER_TYPE,
  ),
  serverDeliveredTimestamp = serverDeliveredTimestamp,
)
