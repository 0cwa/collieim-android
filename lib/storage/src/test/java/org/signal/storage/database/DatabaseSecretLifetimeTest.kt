package org.signal.storage.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DatabaseSecretLifetimeTest {
  private fun lifetime(store: DatabaseSecretStore, check: () -> Boolean, sealer: DatabaseSecretSealer): DatabaseSecretLifetime =
    DatabaseSecretLifetime.acquire(File("/secret-tests/${UUID.randomUUID()}"), store, check, sealer)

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
    val first = lifetime(a, { false }, sealerA)
    val second = lifetime(b, { false }, sealerB)
    val keyA = first.getOrCreateDatabaseSecret()
    val keyB = second.getOrCreateDatabaseSecret()
    assertNotEquals(keyA.asHex(), keyB.asHex())
    assertSame(keyA, first.getOrCreateDatabaseSecret())
    assertSame(keyB, second.getOrCreateDatabaseSecret())
    assertEquals(keyA.asHex(), lifetime(a, { true }, sealerA).getOrCreateDatabaseSecret().asHex())
    assertEquals(keyB.asHex(), lifetime(b, { true }, sealerB).getOrCreateDatabaseSecret().asHex())
    assertThrows(IllegalArgumentException::class.java) { lifetime(a, { true }, sealerB).getOrCreateDatabaseSecret() }
  }

  @Test
  fun `missing secret for existing database fails without writing`() {
    val store = Store()
    val lifetime = lifetime(store, { true }, Sealer("a:"))
    assertThrows(IllegalStateException::class.java) { lifetime.getOrCreateDatabaseSecret() }
    assertNull(store.encryptedSecret)
    assertNull(store.legacyUnencryptedSecret)
  }

  @Test
  fun `legacy secret is sealed and removed`() {
    val store = Store().apply { legacyUnencryptedSecret = "0102" }
    val result = lifetime(store, { true }, Sealer("a:")).getOrCreateDatabaseSecret()
    assertEquals("0102", result.asHex())
    assertEquals("a:0102", store.encryptedSecret)
    assertNull(store.legacyUnencryptedSecret)
  }
  @Test
  fun `concurrent callers share one initialized secret`() {
    val store = Store()
    val lifetime = lifetime(store, { false }, Sealer("a:"))
    val executor = Executors.newFixedThreadPool(8)
    val start = CountDownLatch(1)
    try {
      val calls = (1..8).map { executor.submit<DatabaseSecret> { start.await(); lifetime.getOrCreateDatabaseSecret() } }
      start.countDown()
      val first = calls.first().get(10, TimeUnit.SECONDS)
      calls.forEach { assertSame(first, it.get(10, TimeUnit.SECONDS)) }
      assertEquals("a:" + first.asHex(), store.encryptedSecret)
    } finally {
      executor.shutdownNow()
    }
  }

  @Test
  fun `failed initial write is confirmed on retry before returning`() {
    val store = FailingStore().apply { failEncrypted = true }
    val lifetime = lifetime(store, { false }, Sealer("a:"))
    assertThrows(IllegalStateException::class.java) { lifetime.getOrCreateDatabaseSecret() }
    val pending = store.encryptedSecret
    assertNull(store.persistedEncrypted)
    store.failEncrypted = false
    assertEquals(pending, "a:" + lifetime.getOrCreateDatabaseSecret().asHex())
    assertEquals(pending, store.persistedEncrypted)
  }

  @Test
  fun `failed migration writes and clears can be retried`() {
    val store = FailingStore().apply { legacyUnencryptedSecret = "0102"; failEncrypted = true }
    val lifetime = lifetime(store, { true }, Sealer("a:"))
    assertThrows(IllegalStateException::class.java) { lifetime.getOrCreateDatabaseSecret() }
    assertEquals("0102", store.persistedLegacy)
    store.failEncrypted = false
    store.failClear = true
    assertThrows(IllegalStateException::class.java) { lifetime.getOrCreateDatabaseSecret() }
    assertEquals("a:0102", store.persistedEncrypted)
    store.failClear = false
    assertEquals("0102", lifetime.getOrCreateDatabaseSecret().asHex())
    assertEquals("a:0102", store.persistedEncrypted)
    assertNull(store.persistedLegacy)
  }

  @Test
  fun `malformed secrets never cause replacement`() {
    val legacy = Store().apply { legacyUnencryptedSecret = "zz" }
    assertThrows(IllegalArgumentException::class.java) { lifetime(legacy, { false }, Sealer("a:")).getOrCreateDatabaseSecret() }
    assertEquals("zz", legacy.legacyUnencryptedSecret)
    assertNull(legacy.encryptedSecret)
    val sealed = Store().apply { encryptedSecret = "wrong" }
    assertThrows(IllegalArgumentException::class.java) { lifetime(sealed, { false }, Sealer("a:")).getOrCreateDatabaseSecret() }
    assertEquals("wrong", sealed.encryptedSecret)
  }

  @Test
  fun `cold open of durable sealed secret performs no write`() {
    val store = FailingStore().apply { encryptedSecret = "a:0102"; encryptedWrites = 0 }
    assertEquals("0102", lifetime(store, { true }, Sealer("a:")).getOrCreateDatabaseSecret().asHex())
    assertEquals(0, store.encryptedWrites)
  }

  @Test
  fun `restart reads durable state after each failed migration step`() {
    val store = FailingStore().apply { legacyUnencryptedSecret = "0102"; failEncrypted = true }
    assertThrows(IllegalStateException::class.java) { lifetime(store, { true }, Sealer("a:")).getOrCreateDatabaseSecret() }
    val afterFailedWrite = store.restart()
    assertEquals("0102", lifetime(afterFailedWrite, { true }, Sealer("a:")).getOrCreateDatabaseSecret().asHex())
    assertNull(afterFailedWrite.persistedLegacy)

    store.failEncrypted = false
    store.failClear = true
    assertThrows(IllegalStateException::class.java) { lifetime(store, { true }, Sealer("a:")).getOrCreateDatabaseSecret() }
    val afterFailedClear = store.restart()
    assertEquals("0102", lifetime(afterFailedClear, { true }, Sealer("a:")).getOrCreateDatabaseSecret().asHex())
    assertNull(afterFailedClear.persistedLegacy)
    val afterSuccess = afterFailedClear.restart().apply { encryptedWrites = 0 }
    assertEquals("0102", lifetime(afterSuccess, { true }, Sealer("a:")).getOrCreateDatabaseSecret().asHex())
    assertEquals(0, afterSuccess.encryptedWrites)
  }

  @Test
  fun `restart after failed initial write uses durable absence`() {
    val store = FailingStore().apply { failEncrypted = true }
    assertThrows(IllegalStateException::class.java) { lifetime(store, { false }, Sealer("a:")).getOrCreateDatabaseSecret() }
    val restarted = store.restart()
    assertNull(restarted.encryptedSecret)
    assertThrows(IllegalStateException::class.java) { lifetime(restarted, { true }, Sealer("a:")).getOrCreateDatabaseSecret() }
    val created = lifetime(restarted, { false }, Sealer("a:")).getOrCreateDatabaseSecret()
    assertEquals(created.asHex(), lifetime(restarted.restart(), { true }, Sealer("a:")).getOrCreateDatabaseSecret().asHex())
  }

  @Test
  fun `canonical aliases share an owner and creation lock across simultaneous opens`() {
    val path = File("/secret-tests/${UUID.randomUUID()}/prefs.xml")
    val alias = File(path.parentFile, "nested/../prefs.xml")
    val store = Store()
    val sealer = Sealer("a:")
    val executor = Executors.newFixedThreadPool(8)
    val start = CountDownLatch(1)
    try {
      val calls = (1..8).map { i -> executor.submit<Pair<DatabaseSecretLifetime, DatabaseSecret>> {
        start.await()
        val owner = DatabaseSecretLifetime.acquire(if (i % 2 == 0) path else alias, store, { false }, sealer)
        owner to owner.getOrCreateDatabaseSecret()
      } }
      start.countDown()
      val results = calls.map { it.get(10, TimeUnit.SECONDS) }
      results.forEach { assertSame(results.first().first, it.first); assertSame(results.first().second, it.second) }
      assertEquals("a:" + results.first().second.asHex(), store.encryptedSecret)
    } finally {
      executor.shutdownNow()
    }
  }

  @Test
  fun `unused release invalidates old owner and permits reopen`() {
    val path = File("/secret-tests/${UUID.randomUUID()}")
    val store = Store()
    val sealer = Sealer("a:")
    val old = DatabaseSecretLifetime.acquire(path, store, { false }, sealer)
    DatabaseSecretLifetime.releaseUnused(path, old)
    assertThrows(IllegalStateException::class.java) { old.getOrCreateDatabaseSecret() }
    assertThrows(IllegalStateException::class.java) { DatabaseSecretLifetime.releaseUnused(path, old) }
    val reopened = DatabaseSecretLifetime.acquire(path, store, { false }, sealer)
    reopened.getOrCreateDatabaseSecret()
    assertThrows(IllegalStateException::class.java) { DatabaseSecretLifetime.releaseUnused(path, reopened) }
  }

  @Test
  fun `failed initialization stays pinned and retry confirms pending write`() {
    val path = File("/secret-tests/${UUID.randomUUID()}")
    val store = FailingStore().apply { failEncrypted = true }
    val sealer = Sealer("a:")
    val owner = DatabaseSecretLifetime.acquire(path, store, { false }, sealer)
    assertThrows(IllegalStateException::class.java) { owner.getOrCreateDatabaseSecret() }
    assertThrows(IllegalStateException::class.java) { DatabaseSecretLifetime.releaseUnused(path, owner) }
    val again = DatabaseSecretLifetime.acquire(path, store, { false }, sealer)
    assertSame(owner, again)
    store.failEncrypted = false
    assertEquals(store.encryptedSecret, "a:" + again.getOrCreateDatabaseSecret().asHex())
    assertEquals(store.encryptedSecret, store.persistedEncrypted)
  }

  private class FailingStore : DatabaseSecretStore {
    var encryptedWrites = 0
    fun restart(): FailingStore = FailingStore().also {
      it.legacyUnencryptedSecret = persistedLegacy
      it.encryptedSecret = persistedEncrypted
    }
    var failEncrypted = false
    var failClear = false
    var persistedEncrypted: String? = null
    var persistedLegacy: String? = null
    override var encryptedSecret: String? = null
      set(value) {
        encryptedWrites++
        field = value
        check(!failEncrypted)
        persistedEncrypted = value
      }
    override var legacyUnencryptedSecret: String? = null
      set(value) {
        field = value
        check(value != null || !failClear)
        persistedLegacy = value
      }
  }

}
