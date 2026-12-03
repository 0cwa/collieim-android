/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database.helpers.migration

import android.app.Application
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.SQLiteDatabase

@Suppress("ClassName")
object V334_AddMessageSourceProvenance : SignalDatabaseMigration {
  override fun migrate(context: Application, db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    db.execSQL("ALTER TABLE ${MessageTable.TABLE_NAME} ADD COLUMN ${MessageTable.SOURCE_KIND} INTEGER NOT NULL DEFAULT 0")
    db.execSQL("ALTER TABLE ${MessageTable.TABLE_NAME} ADD COLUMN ${MessageTable.SOURCE_DEVICE_ID} INTEGER DEFAULT NULL")
  }
}
