/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messages.durable

import androidx.sqlite.db.SupportSQLiteDatabase
import org.thoughtcrime.securesms.database.IncomingFollowUpTable

/** A single received job can be larger than an Android CursorWindow. Read in bounded pieces
 * from the same SQLite snapshot, using only schema constants for identifiers. */
internal enum class IncomingPayload(private val table: String, private val column: String) {
  WORK(IncomingFollowUpTable.WORK, "payload"),
  EARLY(IncomingFollowUpTable.EARLY, "message");

  fun read(db: SupportSQLiteDatabase, ordinal: Long, length: Long): ByteArray {
    check(db.inTransaction())
    require(length in 1..IncomingFollowUpCodec.MAX_BYTES.toLong())
    val payload = ByteArray(length.toInt())
    var offset = 0
    while (offset < payload.size) {
      val count = minOf(256 * 1024, payload.size - offset)
      db.query(
        "SELECT substr($column, ?, ?) FROM $table WHERE ordinal = ?",
        arrayOf<Any>(offset + 1, count, ordinal),
      ).use { cursor ->
        check(cursor.moveToFirst())
        val bytes = cursor.getBlob(0)
        check(bytes.size == count)
        bytes.copyInto(payload, offset)
      }
      offset += count
    }
    return payload
  }
}
