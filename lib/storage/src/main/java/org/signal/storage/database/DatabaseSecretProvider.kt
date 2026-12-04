/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.storage.database

import android.content.Context
import org.signal.core.util.crypto.KeyStoreHelper
import org.signal.storage.keyvalue.KeyValueDatabase
import org.signal.storage.keyvalue.PlainTextKeyValueStore
import java.io.File
import java.io.IOException
import java.security.SecureRandom

/** Persistence for one database secret. Setters must synchronously confirm durable writes or throw.
 * Implementations must keep legacy and sealed values separate. A failed write may change in-memory state.
 */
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
class DatabaseSecretLifetime private constructor(
  private val store: DatabaseSecretStore,
  private val existingDatabaseCheck: () -> Boolean,
  private val sealer: DatabaseSecretSealer
) {
  companion object {
    // Canonical preference file path identifies the physical store, including symlink aliases.
    // All access to the secret keys must go through this registry in this process.
    private val owners = mutableMapOf<String, DatabaseSecretLifetime>()

    @Synchronized
    internal fun acquire(file: File, store: DatabaseSecretStore, check: () -> Boolean, sealer: DatabaseSecretSealer): DatabaseSecretLifetime {
      val identity = file.canonicalPath
      return owners.getOrPut(identity) { DatabaseSecretLifetime(store, check, sealer) }
    }

    /** Only an owner that never attempted initialization can be released without draining key users. */
    @Synchronized
    internal fun releaseUnused(file: File, owner: DatabaseSecretLifetime) {
      val identity = file.canonicalPath
      check(owners[identity] === owner) { "Not the current store owner" }
      synchronized(owner) {
        check(!owner.attempted && !owner.released) { "An attempted owner must remain pinned" }
        owner.released = true
        owners.remove(identity)
      }
    }
  }

  private var attempted = false
  private var released = false
  private var pendingLegacyClear = false
  private var pendingEncryptedCommit = false

  @Volatile
  private var instance: DatabaseSecret? = null

  fun getOrCreateDatabaseSecret(): DatabaseSecret = getOrCreateDatabaseSecret(existingDatabaseCheck)

  internal fun getOrCreateDatabaseSecret(check: () -> Boolean): DatabaseSecret = synchronized(this) {
    kotlin.check(!released) { "Database secret owner has been released" }
    attempted = true
    instance ?: getOrCreate(check).also { instance = it }
  }

  private fun writeEncryptedSecret(value: String) {
    pendingEncryptedCommit = true
    store.encryptedSecret = value
    pendingEncryptedCommit = false
  }

  private fun getOrCreate(check: () -> Boolean): DatabaseSecret {
    val unencryptedSecret = store.legacyUnencryptedSecret
    val encryptedSecret = store.encryptedSecret

    return when {
      unencryptedSecret != null -> {
        try {
          require(unencryptedSecret.isNotEmpty() && unencryptedSecret.length % 2 == 0 && unencryptedSecret.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) { "Malformed legacy database secret" }
          val secret = DatabaseSecret.fromHex(unencryptedSecret)
          writeEncryptedSecret(sealer.seal(secret.asBytes()))
          pendingLegacyClear = true
          store.legacyUnencryptedSecret = null
          pendingLegacyClear = false
          secret
        } catch (e: IOException) {
          throw AssertionError(e)
        }
      }
      encryptedSecret != null -> {
        val secret = DatabaseSecret.fromBytes(sealer.unseal(encryptedSecret))
        // A failed commit may have published the value in memory without persisting it.
        if (pendingEncryptedCommit) {
          writeEncryptedSecret(encryptedSecret)
        }
        if (pendingLegacyClear) {
          store.legacyUnencryptedSecret = null
          pendingLegacyClear = false
        }
        secret
      }
      check() -> throw IllegalStateException("Database secret is missing for an existing protected database")
      else -> {
        val secret = ByteArray(32)
        SecureRandom().nextBytes(secret)
        val databaseSecret = DatabaseSecret.fromBytes(secret)
        writeEncryptedSecret(sealer.seal(databaseSecret.asBytes()))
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

  @Volatile
  private var legacyLifetime: DatabaseSecretLifetime? = null

  // The legacy preference name is the application ID, supplied to EncryptedPreferences at startup.
  // Cross-process exclusion and draining every database/key user are required before additional accounts are enabled.
  @Synchronized
  internal fun legacyOwner(context: Context): DatabaseSecretLifetime {
    val file = File(context.applicationInfo.dataDir, "shared_prefs/${context.packageName}.xml")
    val owner = DatabaseSecretLifetime.acquire(file, store, { error("Context required") }, sealer)
    check(legacyLifetime == null || legacyLifetime === owner) { "Legacy preference store changed in this process" }
    legacyLifetime = owner
    return owner
  }

  @JvmStatic
  fun getOrCreateDatabaseSecret(context: Context): DatabaseSecret {
    return legacyOwner(context).getOrCreateDatabaseSecret { existingDatabaseCheck(context) }
  }
}
