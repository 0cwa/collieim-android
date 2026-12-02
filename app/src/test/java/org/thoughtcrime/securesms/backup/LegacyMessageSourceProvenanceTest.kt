/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.backup

import android.app.Application
import io.mockk.every
import io.mockk.mockk
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.thoughtcrime.securesms.backup.proto.SqlStatement
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.testing.JdbcSqliteDatabase
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class LegacyMessageSourceProvenanceTest {
  @Test
  fun `shared legacy and transfer frames omit provenance values without shifting message fields`() {
    JdbcSqliteDatabase.createInMemory().use { source ->
      source.execSQL(CREATE_WITH_PROVENANCE)
      source.execSQL("INSERT INTO message VALUES (1, 'body', 1, 107, 200)")
      val cipher = mockk<SQLiteDatabase>()
      every { cipher.rawQuery("SELECT * FROM message", null) } answers { source.query("SELECT * FROM message") }

      val exported = ByteArrayOutputStream()
      val writer = BackupFrameOutputStream(exported, PASSPHRASE)
      FullBackupExporter.exportTable(MessageTable.TABLE_NAME, cipher, writer, null, null, 0, 1) { false }
      writer.writeEnd()

      val reader = BackupRecordInputStream(exported.toByteArray().inputStream(), PASSPHRASE)
      val statement = checkNotNull(reader.readFrame().statement)
      assertFalse(checkNotNull(statement.statement).contains("source_kind"))
      assertFalse(checkNotNull(statement.statement).contains("source_device_id"))
      assertEquals(3, statement.parameters.size)
      assertTrue(reader.readFrame().end == true)

      for (excludeKeyTables in listOf(false, true)) {
        JdbcSqliteDatabase.createInMemory().use { restored ->
          restored.execSQL(CREATE_WITH_PROVENANCE)
          FullBackupImporter.processStatement(restored, statement, excludeKeyTables)
          FullBackupImporter.clearImportedMessageProvenance(restored)
          assertOrdinaryMessage(restored, hasProvenanceColumns = true)
        }
      }
    }
  }

  @Test
  fun `supplied provenance is discarded and older schemas remain readable`() {
    for (hasProvenanceColumns in listOf(false, true)) {
      JdbcSqliteDatabase.createInMemory().use { restored ->
        restored.execSQL(if (hasProvenanceColumns) CREATE_WITH_PROVENANCE else "CREATE TABLE message (_id INTEGER, body TEXT, date_sent INTEGER)")
        val statement = if (hasProvenanceColumns) "INSERT INTO message VALUES (1, 'body', 2, 107, 200)" else "INSERT INTO message VALUES (1, 'body', 200)"
        FullBackupImporter.processStatement(restored, SqlStatement(statement = statement), false)
        FullBackupImporter.clearImportedMessageProvenance(restored)
        assertOrdinaryMessage(restored, hasProvenanceColumns)
      }
    }
  }

  private fun assertOrdinaryMessage(database: JdbcSqliteDatabase, hasProvenanceColumns: Boolean) {
    database.query("SELECT * FROM message").use { cursor ->
      assertTrue(cursor.moveToFirst())
      assertEquals(1L, cursor.getLong(cursor.getColumnIndexOrThrow("_id")))
      assertEquals("body", cursor.getString(cursor.getColumnIndexOrThrow("body")))
      assertEquals(200L, cursor.getLong(cursor.getColumnIndexOrThrow("date_sent")))
      if (hasProvenanceColumns) {
        assertEquals(0, cursor.getInt(cursor.getColumnIndexOrThrow("source_kind")))
        assertNull(cursor.getString(cursor.getColumnIndexOrThrow("source_device_id")))
      }
      assertFalse(cursor.moveToNext())
    }
  }

  companion object {
    private const val PASSPHRASE = "123456789012345678901234567890"
    private const val CREATE_WITH_PROVENANCE =
      "CREATE TABLE message (_id INTEGER, body TEXT, source_kind INTEGER NOT NULL DEFAULT 0, source_device_id INTEGER DEFAULT NULL, date_sent INTEGER)"
  }
}
