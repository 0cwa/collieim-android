/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import androidx.sqlite.db.SupportSQLiteDatabase

/** Only encrypted, local message storage may own a delivery queue. */
internal object IncomingFollowUpTable {
  const val DELIVERY = "collie_incoming_delivery"
  const val WORK = "collie_incoming_followup"
  const val EARLY = "collie_early_message"

  fun create(db: SupportSQLiteDatabase) {
    db.execSQL(
      """CREATE TABLE IF NOT EXISTS $DELIVERY (
        delivery_id TEXT PRIMARY KEY NOT NULL,
        batch_id TEXT NOT NULL,
        completed_at INTEGER
      )""",
    )
    db.execSQL("CREATE INDEX IF NOT EXISTS collie_delivery_batch ON $DELIVERY(batch_id)")
    db.execSQL("CREATE INDEX IF NOT EXISTS collie_delivery_completed ON $DELIVERY(completed_at)")
    db.execSQL(
      """CREATE TABLE IF NOT EXISTS $WORK (
        ordinal INTEGER PRIMARY KEY AUTOINCREMENT,
        operation_id TEXT UNIQUE NOT NULL,
        batch_id TEXT NOT NULL,
        payload BLOB NOT NULL
      )""",
    )
    db.execSQL("CREATE INDEX IF NOT EXISTS collie_followup_batch ON $WORK(batch_id)")
    db.execSQL(
      """CREATE TABLE IF NOT EXISTS $EARLY (
        ordinal INTEGER PRIMARY KEY AUTOINCREMENT,
        sender INTEGER NOT NULL,
        sent_at INTEGER NOT NULL,
        stored_at INTEGER NOT NULL,
        author_service_id TEXT NOT NULL,
        message BLOB NOT NULL
      )""",
    )
    db.execSQL("CREATE INDEX IF NOT EXISTS collie_early_target ON $EARLY(sender, sent_at)")
    db.execSQL("CREATE INDEX IF NOT EXISTS collie_early_stored ON $EARLY(stored_at)")
    db.execSQL("CREATE INDEX IF NOT EXISTS collie_early_author ON $EARLY(author_service_id)")
  }
}
