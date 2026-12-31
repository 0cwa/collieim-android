/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messages.durable

import androidx.sqlite.db.SupportSQLiteDatabase
import org.signal.core.database.withinTransaction
import org.thoughtcrime.securesms.database.IncomingFollowUpTable.DELIVERY
import org.thoughtcrime.securesms.database.IncomingFollowUpTable.WORK
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Owned by one encrypted message database. Never share deliveries, work IDs or a writer across accounts. */
internal class IncomingFollowUpStore(
  private val dbProvider: () -> SupportSQLiteDatabase,
  private val clock: () -> Long = { System.currentTimeMillis() },
) {
  constructor(
    db: SupportSQLiteDatabase,
    clock: () -> Long = { System.currentTimeMillis() },
  ) : this({ db }, clock)

  data class Pending(val operationId: String, val batchId: String, val work: IncomingFollowUp)

  /** The caller must commit the message and buffered protocol writes in this same transaction. */
  fun beginBatch(): Batch {
    val db = dbProvider()
    check(db.inTransaction())
    return Batch(db, UUID.randomUUID().toString())
  }

  inner class Batch internal constructor(
    private val db: SupportSQLiteDatabase,
    private val id: String,
  ) {
    private val thread = Thread.currentThread()
    private var finished = false
    private var newDeliveries = 0

    private fun requireOpen() = check(Thread.currentThread() === thread && !finished && db.inTransaction())

    fun accept(deliveryId: String): Boolean {
      requireOpen()
      require(deliveryId.isNotBlank())
      db.compileStatement("INSERT OR IGNORE INTO $DELIVERY (delivery_id, batch_id) VALUES (?, ?)").use { statement ->
        statement.bindString(1, deliveryId)
        statement.bindString(2, id)
        if (statement.executeUpdateDelete() == 0) return false
      }
      newDeliveries++
      return true
    }

    fun finish(effects: List<IncomingFollowUp>) {
      requireOpen()
      finished = true
      if (newDeliveries == 0) {
        check(effects.isEmpty())
        return
      }
      for (effect in effects) {
        val payload = IncomingFollowUpCodec.encode(effect)
        db.execSQL(
          "INSERT INTO $WORK (operation_id, batch_id, payload) VALUES (?, ?, ?)",
          arrayOf(UUID.randomUUID().toString(), id, payload),
        )
      }
      if (effects.isEmpty()) markComplete(db, id)
    }
  }

  fun contains(operationId: String): Boolean {
    return dbProvider().query("SELECT 1 FROM $WORK WHERE operation_id = ?", arrayOf(operationId)).use { it.moveToFirst() }
  }

  fun oldest(): Pending? {
    val db = dbProvider()
    return db.withinTransaction {
      db.query("SELECT operation_id, batch_id, ordinal, length(payload) FROM $WORK ORDER BY ordinal LIMIT 1").use { cursor ->
        if (!cursor.moveToFirst()) return@withinTransaction null
        val payload = IncomingPayload.WORK.read(db, cursor.getLong(2), cursor.getLong(3))
        Pending(cursor.getString(0), cursor.getString(1), IncomingFollowUpCodec.decode(payload))
      }
    }
  }

  /** Called after durable confirmation, including the duplicate-import response after a crash. */
  fun complete(pending: Pending) {
    val db = dbProvider()
    db.withinTransaction {
      db.compileStatement("DELETE FROM $WORK WHERE operation_id = ? AND batch_id = ?").use { statement ->
        statement.bindString(1, pending.operationId)
        statement.bindString(2, pending.batchId)
        check(statement.executeUpdateDelete() == 1) { "Already completed or stale incoming work" }
      }
      markComplete(db, pending.batchId)
    }
  }

  private fun markComplete(db: SupportSQLiteDatabase, id: String) {
    val now = clock()
    db.execSQL(
      "UPDATE $DELIVERY SET completed_at = ? WHERE batch_id = ? AND NOT EXISTS (SELECT 1 FROM $WORK WHERE batch_id = ?)",
      arrayOf<Any>(now, id, id),
    )
    // Keep completed identifiers for Signal's documented mailbox lifetime, measured
    // from local completion. Never age out outstanding work or its delivery claim.
    // https://signal.org/blog/a-synchronized-start-for-linked-devices/
    val cutoff = now - TimeUnit.DAYS.toMillis(45)
    if (cutoff > 0L) {
      db.execSQL("DELETE FROM $DELIVERY WHERE completed_at < ?", arrayOf(cutoff))
    }
  }
}
