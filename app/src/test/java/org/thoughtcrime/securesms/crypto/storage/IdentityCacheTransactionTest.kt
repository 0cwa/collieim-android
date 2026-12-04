package org.thoughtcrime.securesms.crypto.storage

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifySequence
import org.junit.Assert.assertThrows
import org.junit.Test
import org.thoughtcrime.securesms.database.IdentityTable
import org.thoughtcrime.securesms.database.SQLiteDatabase

class IdentityCacheTransactionTest {
  @Test
  fun `each cache locks and writes its own table for the same address`() {
    val firstDb = mockk<SQLiteDatabase>(relaxed = true)
    val secondDb = mockk<SQLiteDatabase>(relaxed = true)
    val first = mockk<IdentityTable>(relaxed = true) { every { writableDatabase } returns firstDb }
    val second = mockk<IdentityTable>(relaxed = true) { every { writableDatabase } returns secondDb }
    val firstStore = SignalBaseIdentityKeyStore(mockk<Context>(), first)
    val secondStore = SignalBaseIdentityKeyStore(mockk<Context>(), second)

    firstStore.delete("same-address")
    secondStore.delete("same-address")

    verifySequence {
      first.writableDatabase
      firstDb.beginTransaction()
      first.delete("same-address")
      firstDb.setTransactionSuccessful()
      firstDb.endTransaction()
      second.writableDatabase
      secondDb.beginTransaction()
      second.delete("same-address")
      secondDb.setTransactionSuccessful()
      secondDb.endTransaction()
    }
  }

  @Test
  fun `failed write ends its transaction without marking success`() {
    val db = mockk<SQLiteDatabase>(relaxed = true)
    val table = mockk<IdentityTable>(relaxed = true) { every { writableDatabase } returns db }
    every { table.delete("same-address") } throws IllegalStateException("write failed")
    val store = SignalBaseIdentityKeyStore(mockk<Context>(), table)

    assertThrows(IllegalStateException::class.java) { store.delete("same-address") }
    verify(exactly = 0) { db.setTransactionSuccessful() }
    verify(exactly = 1) { db.endTransaction() }
  }
}
