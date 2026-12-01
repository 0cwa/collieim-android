/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database.helpers.migration

import android.app.Application
import org.thoughtcrime.securesms.database.SQLiteDatabase

/** A device-local expiry deadline independent of the duration displayed in timer notices. */
@Suppress("ClassName")
object V334_AddLocalEventExpiry : SignalDatabaseMigration {
  override fun migrate(context: Application, db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    db.execSQL("ALTER TABLE message ADD COLUMN local_event_expires_at INTEGER NOT NULL DEFAULT 0")
    db.execSQL("CREATE INDEX IF NOT EXISTS message_local_event_expiry_index ON message (local_event_expires_at) WHERE local_event_expires_at > 0")
  }
}
