package org.thoughtcrime.securesms.account

import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.UUID

/** Experimental local-only storage. Do not call until every restore and export path handles it. */
internal class AccountIdentityStore(private val db: SupportSQLiteDatabase) {
  companion object {
    internal const val TABLE = "collie_account_identity"
    private const val CREATE = "CREATE TABLE IF NOT EXISTS $TABLE (slot INTEGER PRIMARY KEY CHECK (slot = 1), account_id TEXT NOT NULL)"
  }

  /** Returns only after the outermost transaction commits. A failed commit must be retried by rereading. */
  fun getOrCreate(expected: UUID? = null): UUID = transaction {
    db.execSQL(CREATE)
    val existing = readRow()
    if (existing != null) {
      check(expected == null || existing == expected) { "Account identity mismatch" }
      existing
    } else {
      val created = expected ?: UUID.randomUUID()
      db.execSQL("INSERT INTO $TABLE (slot, account_id) VALUES (1, ?)", arrayOf(created.toString()))
      check(readRow() == created) { "Account identity was not stored" }
      created
    }
  }

  fun read(): UUID? = transaction {
    val exists = db.query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(TABLE)).use { it.moveToFirst() }
    if (exists) readRow() else null
  }

  /** Verify an established identity without initializing an empty database. */
  fun requireExisting(expected: UUID): UUID = transaction {
    val exists = db.query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(TABLE)).use { it.moveToFirst() }
    check(exists) { "Account identity is missing" }
    val actual = checkNotNull(readRow()) { "Account identity is missing" }
    check(actual == expected) { "Account identity mismatch" }
    actual
  }

  private fun readRow(): UUID? = db.query("SELECT slot, account_id, typeof(slot) FROM $TABLE").use { cursor ->
    if (!cursor.moveToFirst()) return@use null
    check(cursor.getString(2) == "integer" && cursor.getLong(0) == 1L && !cursor.isNull(1)) { "Invalid account identity row" }
    val value = cursor.getString(1)
    val id = try { UUID.fromString(value) } catch (e: IllegalArgumentException) { throw IllegalStateException("Invalid account identity", e) }
    check(id.toString() == value && !cursor.moveToNext()) { "Invalid account identity row" }
    id
  }

  private fun <T> transaction(block: () -> T): T {
    check(!db.inTransaction()) { "Account identity requires an outermost transaction" }
    db.beginTransaction()
    try {
      val result = block()
      db.setTransactionSuccessful()
      return result
    } finally {
      db.endTransaction()
    }
  }
}
