/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.thoughtcrime.securesms.testing.JdbcSqliteDatabase
import org.thoughtcrime.securesms.testing.TestSignalDatabase

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class DatabaseTableTest {

  @Test
  fun referenceTablesBelongToTheirDatabase() {
    val first = createDatabase(SignalDatabase.DATABASE_NAME)
    val second = createDatabase(SignalDatabase.DATABASE_NAME)
    val snapshot = createDatabase("remote-signal-snapshot.db")

    assertTrue(first.recipientIdDatabaseTables.isNotEmpty())
    assertTrue(first.threadIdDatabaseTables.isNotEmpty())
    assertTrue(second.recipientIdDatabaseTables.isNotEmpty())
    assertTrue(second.threadIdDatabaseTables.isNotEmpty())
    assertTrue(first.recipientIdDatabaseTables.intersect(second.recipientIdDatabaseTables).isEmpty())
    assertTrue(first.threadIdDatabaseTables.intersect(second.threadIdDatabaseTables).isEmpty())
    assertTrue(snapshot.recipientIdDatabaseTables.isEmpty())
    assertTrue(snapshot.threadIdDatabaseTables.isEmpty())
    first.close()
    second.close()
    snapshot.close()
  }

  private fun createDatabase(name: String): TestSignalDatabase {
    val db = JdbcSqliteDatabase.createInMemory()
    return TestSignalDatabase(ApplicationProvider.getApplicationContext(), db, db, name)
  }
}
