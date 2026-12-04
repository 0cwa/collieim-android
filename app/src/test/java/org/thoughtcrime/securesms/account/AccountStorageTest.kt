package org.thoughtcrime.securesms.account

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.signal.storage.database.DatabaseSecret
import org.signal.storage.database.DatabaseSecretSealer
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.thoughtcrime.securesms.database.SignalDatabase
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class AccountStorageTest {
  @get:Rule
  val temporaryFolder = TemporaryFolder()

  @Test
  fun ownersBindSecretsToTheirOwnPreferencesAndRetry() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val a = context.getSharedPreferences("owner-a", Context.MODE_PRIVATE)
    val b = context.getSharedPreferences("owner-b", Context.MODE_PRIVATE)
    a.edit().clear().commit()
    b.edit().clear().commit()
    class Sealer(val prefix: String) : DatabaseSecretSealer {
      var fail = false
      override fun seal(secret: ByteArray): String {
        check(!fail)
        return prefix + DatabaseSecret.fromBytes(secret).asHex()
      }
      override fun unseal(sealed: String): ByteArray {
        require(sealed.startsWith(prefix))
        return DatabaseSecret.fromHex(sealed.removePrefix(prefix)).asBytes()
      }
    }
    val sealA = Sealer("a:").apply { fail = true }
    val sealB = Sealer("b:")
    val ownerA = OwnedPreferences(a, sealA)
    val ownerB = OwnedPreferences(b, sealB)
    assertThrows(IllegalStateException::class.java) { ownerA.secretLifetime.getOrCreateDatabaseSecret { false } }
    val secretB = ownerB.secretLifetime.getOrCreateDatabaseSecret { false }
    assertFalse(a.contains("pref_database_encrypted_secret"))
    sealA.fail = false
    val secretA = ownerA.secretLifetime.getOrCreateDatabaseSecret { false }
    assertSame(secretA, ownerA.secretLifetime.getOrCreateDatabaseSecret { true })
    assertNotEquals(secretA.asHex(), secretB.asHex())
    assertEquals(secretA.asHex(), OwnedPreferences(a, sealA).secretLifetime.getOrCreateDatabaseSecret { true }.asHex())
    assertEquals(secretB.asHex(), OwnedPreferences(b, sealB).secretLifetime.getOrCreateDatabaseSecret { true }.asHex())
    assertThrows(IllegalArgumentException::class.java) { OwnedPreferences(a, sealB).secretLifetime.getOrCreateDatabaseSecret { true } }
  }

  @Test
  fun legacyLocationsMatchExistingStorage() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val storage = AccountStorage.legacy(context)
    assertEquals("signal.db", storage.databaseName)
    assertEquals(context.getDatabasePath("signal.db"), storage.databaseFile())
    assertEquals(context.getDir("parts", Context.MODE_PRIVATE), storage.attachmentDirectory())
  }

  @Test
  fun legacyUsesSuppliedContextEvenWhenApplicationContextIsNullOrDifferent() {
    val application = ApplicationProvider.getApplicationContext<Context>()
    for (hasApplicationContext in listOf(false, true)) {
      val root = temporaryFolder.newFolder()
      val database = File(root, SignalDatabase.DATABASE_NAME)
      val parts = File(root, "parts")
      val wrapper = object : ContextWrapper(application) {
        override fun getApplicationContext(): Context? = if (hasApplicationContext) application else null
        override fun getDatabasePath(name: String): File = File(root, name)
        override fun getDir(name: String, mode: Int): File = File(root, name)
      }

      val storage = AccountStorage.legacy(wrapper)
      assertEquals(database, storage.databaseFile())
      assertEquals(parts, storage.attachmentDirectory())
      assertEquals(database, SignalDatabase.getDatabaseFile(wrapper))
      assertFalse(SignalDatabase.databaseFileExists(wrapper))
      assertTrue(database.createNewFile())
      assertTrue(SignalDatabase.databaseFileExists(wrapper))
    }
  }
}
