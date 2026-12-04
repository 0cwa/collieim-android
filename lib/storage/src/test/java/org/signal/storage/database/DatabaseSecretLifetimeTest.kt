package org.signal.storage.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class DatabaseSecretLifetimeTest {
  private class Store : DatabaseSecretStore {
    override var legacyUnencryptedSecret: String? = null
    override var encryptedSecret: String? = null
  }

  private class Sealer(private val prefix: String) : DatabaseSecretSealer {
    override fun seal(secret: ByteArray): String = prefix + DatabaseSecret.fromBytes(secret).asHex()
    override fun unseal(sealed: String): ByteArray {
      require(sealed.startsWith(prefix))
      return DatabaseSecret.fromHex(sealed.removePrefix(prefix)).asBytes()
    }
  }

  @Test
  fun `lifetimes isolate persisted secrets and caches and reopen their own keys`() {
    val a = Store()
    val b = Store()
    val sealerA = Sealer("a:")
    val sealerB = Sealer("b:")
    val first = DatabaseSecretLifetime(a, { false }, sealerA)
    val second = DatabaseSecretLifetime(b, { false }, sealerB)
    val keyA = first.getOrCreateDatabaseSecret()
    val keyB = second.getOrCreateDatabaseSecret()
    assertNotEquals(keyA.asHex(), keyB.asHex())
    assertSame(keyA, first.getOrCreateDatabaseSecret())
    assertSame(keyB, second.getOrCreateDatabaseSecret())
    assertEquals(keyA.asHex(), DatabaseSecretLifetime(a, { true }, sealerA).getOrCreateDatabaseSecret().asHex())
    assertEquals(keyB.asHex(), DatabaseSecretLifetime(b, { true }, sealerB).getOrCreateDatabaseSecret().asHex())
    assertThrows(IllegalArgumentException::class.java) { DatabaseSecretLifetime(a, { true }, sealerB).getOrCreateDatabaseSecret() }
  }

  @Test
  fun `missing secret for existing database fails without writing`() {
    val store = Store()
    val lifetime = DatabaseSecretLifetime(store, { true }, Sealer("a:"))
    assertThrows(IllegalStateException::class.java) { lifetime.getOrCreateDatabaseSecret() }
    assertNull(store.encryptedSecret)
    assertNull(store.legacyUnencryptedSecret)
  }

  @Test
  fun `legacy secret is sealed and removed`() {
    val store = Store().apply { legacyUnencryptedSecret = "0102" }
    val result = DatabaseSecretLifetime(store, { true }, Sealer("a:")).getOrCreateDatabaseSecret()
    assertEquals("0102", result.asHex())
    assertEquals("a:0102", store.encryptedSecret)
    assertNull(store.legacyUnencryptedSecret)
  }
}
