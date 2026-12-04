package org.thoughtcrime.securesms.account

import android.app.Application
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.thoughtcrime.securesms.testing.JdbcSqliteDatabase
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class AccountIdentityStoreTest {
  private val db = JdbcSqliteDatabase.createInMemory()
  private val store = AccountIdentityStore(db)

  @After fun close() = db.close()

  @Test fun `creation is durable and never replaces an established id`() {
    assertNull(store.read())
    val id = store.getOrCreate()
    assertEquals(id, AccountIdentityStore(db).getOrCreate())
    assertThrows(IllegalStateException::class.java) { store.getOrCreate(UUID.randomUUID()) }
    assertEquals(id, store.read())
  }

  @Test fun `malformed identity fails closed`() {
    store.getOrCreate()
    db.execSQL("UPDATE collie_account_identity SET account_id = 'bad'")
    assertThrows(IllegalStateException::class.java) { store.read() }
    assertThrows(IllegalStateException::class.java) { store.getOrCreate() }
  }

  @Test fun `validation does not initialize a missing identity`() {
    val expected = UUID.randomUUID()
    assertThrows(IllegalStateException::class.java) { store.requireExisting(expected) }
    assertNull(store.read())
    assertEquals(expected, store.getOrCreate(expected))
    assertEquals(expected, store.requireExisting(expected))
    assertThrows(IllegalStateException::class.java) { store.requireExisting(UUID.randomUUID()) }
  }

  @Test fun `suppressed identity insertion fails closed`() {
    db.execSQL("CREATE TABLE collie_account_identity (slot INTEGER PRIMARY KEY, account_id TEXT NOT NULL)")
    db.execSQL("CREATE TRIGGER suppress_identity BEFORE INSERT ON collie_account_identity BEGIN SELECT RAISE(IGNORE); END")
    assertThrows(IllegalStateException::class.java) { store.getOrCreate() }
    assertNull(store.read())
  }

  @Test fun `noninteger slot is rejected`() {
    db.execSQL("CREATE TABLE collie_account_identity (slot TEXT, account_id TEXT)")
    db.execSQL("INSERT INTO collie_account_identity VALUES ('1', ?)", arrayOf(UUID.randomUUID().toString()))
    assertThrows(IllegalStateException::class.java) { store.read() }
  }

  @Test fun `wide integer slot is rejected`() {
    db.execSQL("CREATE TABLE collie_account_identity (slot INTEGER, account_id TEXT)")
    db.execSQL("INSERT INTO collie_account_identity VALUES (4294967297, ?)", arrayOf(UUID.randomUUID().toString()))
    assertThrows(IllegalStateException::class.java) { store.read() }
  }

  @Test fun `nested transaction cannot publish an uncommitted id`() {
    db.beginTransaction()
    try {
      assertThrows(IllegalStateException::class.java) { store.getOrCreate() }
    } finally {
      db.endTransaction()
    }
    assertNull(store.read())
  }

  @Test fun `failed insertion rolls back table creation`() {
    val failure = object : androidx.sqlite.db.SupportSQLiteDatabase by db {
      override fun execSQL(sql: String, bindArgs: Array<out Any?>) {
        if (sql.startsWith("INSERT INTO collie_account_identity")) throw IllegalStateException("injected")
        db.execSQL(sql, bindArgs)
      }
    }
    assertThrows(IllegalStateException::class.java) { AccountIdentityStore(failure).getOrCreate() }
    assertNull(store.read())
  }

  @Test fun `lost commit result is recovered by rereading`() {
    val failure = object : androidx.sqlite.db.SupportSQLiteDatabase by db {
      override fun endTransaction() {
        db.endTransaction()
        throw IllegalStateException("injected after commit")
      }
    }
    assertThrows(IllegalStateException::class.java) { AccountIdentityStore(failure).getOrCreate() }
    val committed = store.read()!!
    assertEquals(committed, store.getOrCreate())
  }

  @Test fun `failure before commit rolls back`() {
    val failure = object : androidx.sqlite.db.SupportSQLiteDatabase by db {
      override fun setTransactionSuccessful() { throw IllegalStateException("injected before commit") }
    }
    assertThrows(IllegalStateException::class.java) { AccountIdentityStore(failure).getOrCreate() }
    assertNull(store.read())
  }
}
