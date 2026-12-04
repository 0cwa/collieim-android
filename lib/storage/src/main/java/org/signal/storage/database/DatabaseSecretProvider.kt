/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.storage.database

import android.content.Context
import org.signal.core.util.crypto.KeyStoreHelper
import org.signal.storage.keyvalue.KeyValueDatabase
import org.signal.storage.keyvalue.PlainTextKeyValueStore
import java.io.IOException
import java.security.SecureRandom

/** Persistence for one database secret. Implementations must keep legacy and sealed values separate. */
interface DatabaseSecretStore {
  var legacyUnencryptedSecret: String?
  var encryptedSecret: String?
}

/** Seals and unseals the serialized representation used by a secret store. */
interface DatabaseSecretSealer {
  fun seal(secret: ByteArray): String
  fun unseal(sealed: String): ByteArray
}

/** One secret's persistence, protection and cache lifetime. */
class DatabaseSecretLifetime(
  private val store: DatabaseSecretStore,
  private val existingDatabaseCheck: () -> Boolean,
  private val sealer: DatabaseSecretSealer
) {
  @Volatile
  private var instance: DatabaseSecret? = null

  fun getOrCreateDatabaseSecret(): DatabaseSecret = getOrCreateDatabaseSecret(existingDatabaseCheck)

  internal fun getOrCreateDatabaseSecret(check: () -> Boolean): DatabaseSecret {
    if (instance == null) {
      synchronized(this) {
        if (instance == null) {
          instance = getOrCreate(check)
        }
      }
    }
    return instance!!
  }

  private fun getOrCreate(check: () -> Boolean): DatabaseSecret {
    val unencryptedSecret = store.legacyUnencryptedSecret
    val encryptedSecret = store.encryptedSecret

    return when {
      unencryptedSecret != null -> {
        try {
          val secret = DatabaseSecret.fromHex(unencryptedSecret)
          store.encryptedSecret = sealer.seal(secret.asBytes())
          store.legacyUnencryptedSecret = null
          secret
        } catch (e: IOException) {
          throw AssertionError(e)
        }
      }
      encryptedSecret != null -> DatabaseSecret.fromBytes(sealer.unseal(encryptedSecret))
      check() -> throw IllegalStateException("Database secret is missing for an existing protected database")
      else -> {
        val secret = ByteArray(32)
        SecureRandom().nextBytes(secret)
        val databaseSecret = DatabaseSecret.fromBytes(secret)
        store.encryptedSecret = sealer.seal(databaseSecret.asBytes())
        databaseSecret
      }
    }
  }
}

/** Legacy process-wide entry point. */
object DatabaseSecretProvider {
  /** The app adds its main database check to the key-value database check. */
  @JvmStatic
  @Volatile
  var existingDatabaseCheck: (Context) -> Boolean = { KeyValueDatabase.exists(it) }

  private val store = object : DatabaseSecretStore {
    override var legacyUnencryptedSecret: String?
      get() = PlainTextKeyValueStore.databaseLegacyUnencryptedSecret
      set(value) { PlainTextKeyValueStore.databaseLegacyUnencryptedSecret = value }
    override var encryptedSecret: String?
      get() = PlainTextKeyValueStore.databaseEncryptedSecret
      set(value) { PlainTextKeyValueStore.databaseEncryptedSecret = value }
  }
  private val sealer = object : DatabaseSecretSealer {
    override fun seal(secret: ByteArray): String = KeyStoreHelper.seal(secret).serialize()
    override fun unseal(sealed: String): ByteArray = KeyStoreHelper.unseal(KeyStoreHelper.SealedData.fromString(sealed))
  }

  private val legacyLifetime = DatabaseSecretLifetime(store, { error("Context required") }, sealer)

  @JvmStatic
  fun getOrCreateDatabaseSecret(context: Context): DatabaseSecret {
    return legacyLifetime.getOrCreateDatabaseSecret { existingDatabaseCheck(context) }
  }
}
