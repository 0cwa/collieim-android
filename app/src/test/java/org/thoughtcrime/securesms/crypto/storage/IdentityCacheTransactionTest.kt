package org.thoughtcrime.securesms.crypto.storage

import android.content.Context
import io.mockk.*
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.thoughtcrime.securesms.database.IdentityTable
import org.thoughtcrime.securesms.database.SQLiteDatabase
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.IdentityStoreRecord

class IdentityCacheTransactionTest {
  private val global = mockk<SignalDatabase>()
  private val globalTable = mockk<IdentityTable>()
  private val injectedTable = mockk<IdentityTable>(relaxed = true)
  private val db = mockk<SQLiteDatabase>(relaxed = true)

  @Before fun setup() {
    mockkObject(SignalDatabase)
    every { SignalDatabase.instance } returns global
    every { global.identityTable } returns globalTable
    every { globalTable.writableDatabase } returns db
  }

  @After fun cleanup() = unmockkObject(SignalDatabase)

  @Test fun `delete uses global transaction and injected table`() {
    val store = SignalBaseIdentityKeyStore(mockk<Context>(), injectedTable)
    store.delete("address")
    verifyOrder {
      SignalDatabase.instance
      global.identityTable
      globalTable.writableDatabase
      db.beginTransaction()
      injectedTable.delete("address")
      db.setTransactionSuccessful()
      db.endTransaction()
    }
    verify(exactly = 0) { injectedTable.writableDatabase }
  }

  @Test fun `failed delete ends transaction without marking success`() {
    every { injectedTable.delete("address") } throws IllegalStateException("write failed")
    val store = SignalBaseIdentityKeyStore(mockk<Context>(), injectedTable)
    assertThrows(IllegalStateException::class.java) { store.delete("address") }
    verify(exactly = 0) { db.setTransactionSuccessful() }
    verify(exactly = 1) { db.endTransaction() }
  }

  @Test fun `identity lookup reflects a rolled back transaction`() {
    val cacheClass = Class.forName("org.thoughtcrime.securesms.crypto.storage.SignalBaseIdentityKeyStore\u0024Cache")
    val constructor = cacheClass.getDeclaredConstructor(IdentityTable::class.java).apply { isAccessible = true }
    val get = cacheClass.getDeclaredMethod("get", String::class.java).apply { isAccessible = true }
    val cache = constructor.newInstance(injectedTable)
    val uncommitted = mockk<IdentityStoreRecord>()
    every { injectedTable.getIdentityStoreRecord("address") } returnsMany listOf(uncommitted, null)

    assertSame(uncommitted, get.invoke(cache, "address"))
    assertNull(get.invoke(cache, "address"))
  }
}
