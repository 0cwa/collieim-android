package org.thoughtcrime.securesms.account

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.storage.database.DatabaseSecret
import org.signal.storage.keyvalue.KeyValueDataSet
import org.signal.storage.keyvalue.KeyValueDatabase
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class KeyValueOwnerTest {
  @Test
  fun distinctOwnersReopenTheirOwnEncryptedValues() {
    val base = InstrumentationRegistry.getInstrumentation().targetContext
    val prefix = "owner-test-${UUID.randomUUID()}"
    val names = listOf("$prefix-a.db", "$prefix-b.db")
    val contexts = names.map { mapped ->
      object : ContextWrapper(base) {
        override fun getDatabasePath(name: String) = base.getDatabasePath(if (name == KeyValueDatabase.DATABASE_NAME) mapped else name)
      }
    }
    val secrets = listOf(DatabaseSecret.fromBytes(ByteArray(32) { 1 }), DatabaseSecret.fromBytes(ByteArray(32) { 2 }))
    fun open(index: Int) = KeyValueDatabase.createForOwner(contexts[index], secrets[index], KeyValueDatabase.DATABASE_NAME)
    try {
      assertNotEquals(contexts[0].getDatabasePath(KeyValueDatabase.DATABASE_NAME), contexts[1].getDatabasePath(KeyValueDatabase.DATABASE_NAME))
      for (i in contexts.indices) {
        val db = open(i)
        try {
          db.writeDataSet(KeyValueDataSet().apply { putString("shared", "value-$i") }, emptyList())
        } finally {
          db.close()
        }
      }
      for (i in contexts.indices.reversed()) {
        val db = open(i)
        try {
          assertEquals("value-$i", db.getDataSet().getString("shared", null))
        } finally {
          db.close()
        }
      }
    } finally {
      names.forEach { base.deleteDatabase(it) }
    }
  }
}
