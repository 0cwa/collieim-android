package org.thoughtcrime.securesms.account

import android.content.Context
import android.content.SharedPreferences
import org.thoughtcrime.securesms.BuildConfig
import org.thoughtcrime.securesms.components.KeyboardAwareLinearLayout
import org.thoughtcrime.securesms.crypto.EncryptedPreferences
import org.signal.storage.keyvalue.KeyValueDatabase
import org.signal.storage.keyvalue.PlainTextKeyValueStore
import org.signal.storage.database.DatabaseSecretSealer
import org.signal.storage.database.DatabaseSecretLifetime
import org.signal.storage.database.DatabaseSecretProvider
import org.signal.storage.database.KeystoreDatabaseSecretSealer
import org.signal.storage.database.PreferenceDatabaseSecretStore
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.JobDatabase
import org.thoughtcrime.securesms.database.LocalMetricsDatabase
import org.thoughtcrime.securesms.database.LogDatabase
import org.thoughtcrime.securesms.database.MegaphoneDatabase
import org.signal.core.util.crypto.AttachmentSecretProvider
import org.signal.core.util.crypto.AttachmentSecretStore
import java.io.File

/** Storage locations for the currently supported, legacy account only.
 *
 * This does not isolate preferences, secrets, or process state. Do not use it to
 * select another account until those dependencies are account-bound as well.
 */
class AccountStorage private constructor(internal val root: AccountRoot) {
  val databaseName: String = SignalDatabase.DATABASE_NAME

  fun databaseFile(): File = root.databaseFile(databaseName)

  fun attachmentDirectory(): File = root.attachmentDirectory

  companion object {
    @Synchronized
    fun legacy(context: Context): AccountStorage {
      val root = legacyOwner?.root ?: AccountRoot(context)
      root.requireSame(context)
      return AccountStorage(root)
    }

    private var legacyOwner: OwnedPreferences? = null

    @JvmStatic
    @Synchronized
    fun getLegacySecurePreferences(context: Context): SharedPreferences {
      return getLegacyOwner(context).preferences
    }

    @JvmStatic
    fun getLegacyAttachmentSecretProvider(context: Context): AttachmentSecretProvider {
      val owner = getLegacyOwner(context)
      val files = listOf(context.getDatabasePath(SignalDatabase.DATABASE_NAME), context.getDatabasePath(KeyValueDatabase.DATABASE_NAME))
      return owner.attachmentProvider(context, { files.any(File::exists) })
    }

    @Synchronized
    private fun getLegacyOwner(context: Context): OwnedPreferences =
      (legacyOwner ?: createLegacyOwner(context).also { legacyOwner = it }).also { it.requireRoot(context) }

    private fun createLegacyOwner(context: Context): OwnedPreferences {
      val preferences = EncryptedPreferences.create(context, BuildConfig.APPLICATION_ID).apply {
        setEncryptionFilter { key ->
          when (key) {
            PlainTextKeyValueStore.THEME,
            PlainTextKeyValueStore.DYNAMIC_COLORS_ENABLED,
            PlainTextKeyValueStore.LANGUAGE,
            PlainTextKeyValueStore.PASSPHRASE_LOCK_ENABLED,
            PlainTextKeyValueStore.PASSPHRASE_LOCK_NOTIFICATIONS_ENABLED,
            PlainTextKeyValueStore.BIOMETRIC_SCREEN_LOCK_ENABLED,
            PlainTextKeyValueStore.SYSTEM_EMOJI_PREFERRED,
            PlainTextKeyValueStore.DIRECTORY_REFRESH_TIME,
            PlainTextKeyValueStore.REFRESH_FCM_TOKEN_REQUIRED,
            PlainTextKeyValueStore.FIRST_INSTALL_VERSION,
            KeyboardAwareLinearLayout.KEYBOARD_HEIGHT_LANDSCAPE,
            KeyboardAwareLinearLayout.KEYBOARD_HEIGHT_PORTRAIT -> false
            else -> true
          }
        }
      }
      val root = AccountRoot(context)
      return OwnedPreferences(preferences, KeystoreDatabaseSecretSealer, root) { root.attachmentDatabaseExists() }.also { owner ->
        DatabaseSecretProvider.bindLegacyOwner { caller ->
          owner.requireRoot(caller)
          owner.secretLifetime.getOrCreateDatabaseSecret { root.protectedDatabaseExists() || DatabaseSecretProvider.existingDatabaseCheck(caller) }
        }
      }
    }
    internal fun attachmentDatabaseExists(context: Context): Boolean =
      SignalDatabase.databaseFileExists(context) || KeyValueDatabase.exists(context)

    internal fun protectedDatabaseExists(context: Context): Boolean =
      attachmentDatabaseExists(context) || listOf(
        JobDatabase.DATABASE_NAME,
        LocalMetricsDatabase.DATABASE_NAME,
        LogDatabase.DATABASE_NAME,
        MegaphoneDatabase.DATABASE_NAME
      ).any { context.getDatabasePath(it).exists() }
  }
}

/** Immutable physical locations owned by one account. The process-wide legacy owner
 * rejects callers from another root rather than sharing its cached secrets with them. */
internal class AccountRoot(context: Context) {
  private val databaseDirectory = context.getDatabasePath(SignalDatabase.DATABASE_NAME).absoluteFile.parentFile!!.canonicalFile
  val attachmentDirectory: File = context.getDir("parts", Context.MODE_PRIVATE).canonicalFile

  fun databaseFile(name: String): File = File(databaseDirectory, name)

  fun requireSame(context: Context) {
    val candidate = context.getDatabasePath(SignalDatabase.DATABASE_NAME).absoluteFile.parentFile!!.canonicalFile
    require(candidate == databaseDirectory && context.getDir("parts", Context.MODE_PRIVATE).canonicalFile == attachmentDirectory) {
      "Storage context does not belong to the initialized account root"
    }
  }

  fun attachmentDatabaseExists(): Boolean = listOf(SignalDatabase.DATABASE_NAME, KeyValueDatabase.DATABASE_NAME).any { databaseFile(it).exists() }
  fun protectedDatabaseExists(): Boolean = attachmentDatabaseExists() || listOf(
    JobDatabase.DATABASE_NAME, LocalMetricsDatabase.DATABASE_NAME, LogDatabase.DATABASE_NAME, MegaphoneDatabase.DATABASE_NAME
  ).any { databaseFile(it).exists() }
}

/** The lifetime always reads the preferences held by this same owner. */
internal class OwnedPreferences(val preferences: SharedPreferences, sealer: DatabaseSecretSealer, internal val root: AccountRoot? = null, private val ownerDatabaseExists: () -> Boolean = { false }) {
  fun requireRoot(context: Context) { root?.requireSame(context) }
  val secretLifetime = DatabaseSecretLifetime(PreferenceDatabaseSecretStore(preferences), { error("Context required") }, sealer)

  private var attachment: AttachmentSecretProvider? = null
  private val attachmentDatabaseChecks = mutableMapOf<String, () -> Boolean>()
  private val attachmentStore = PreferenceAttachmentSecretStore(preferences) {
    ownerDatabaseExists() || attachmentDatabaseChecks.values.any { it() }
  }

  @Synchronized
  fun attachmentProvider(context: Context, existingDatabase: () -> Boolean, sealer: AttachmentSecretProvider.Sealer = AttachmentSecretProvider.KEYSTORE_SEALER): AttachmentSecretProvider {
    requireRoot(context)
    synchronized(attachmentStore) {
      val appContext = context.applicationContext ?: context
      val contexts = if (root == null) listOf(context, appContext) else listOf(context)
      val roots = contexts.flatMap { root ->
        listOf(root.getDatabasePath(SignalDatabase.DATABASE_NAME).absolutePath, root.getDatabasePath(KeyValueDatabase.DATABASE_NAME).absolutePath)
      }.joinToString("|")
      attachmentDatabaseChecks[roots] = existingDatabase
      attachmentStore.getAttachmentEncryptedSecret(context)
      return attachment ?: AttachmentSecretProvider(context, attachmentStore, sealer).also { attachment = it }
    }
  }
}

/** Attachment keys and their database existence check belong to the same preferences owner. */
internal class PreferenceAttachmentSecretStore(private val preferences: SharedPreferences, private val existingDatabase: () -> Boolean) : AttachmentSecretStore {
  private val legacy = "pref_attachment_unencrypted_secret"
  private val encrypted = "pref_attachment_encrypted_secret"

  private fun read(key: String): String? {
    val value = preferences.getString(key, null)
    if (value == null && preferences.getString(legacy, null) == null && preferences.getString(encrypted, null) == null && existingDatabase()) {
      throw IllegalStateException("Attachment secret is missing for an existing protected database")
    }
    return value
  }

  override fun getAttachmentUnencryptedSecret(context: Context): String? = read(legacy)
  override fun getAttachmentEncryptedSecret(context: Context): String? = read(encrypted)
  override fun setAttachmentEncryptedSecret(context: Context, secret: String) {
    check(preferences.edit().putString(encrypted, secret).commit()) { "Failed to persist attachment secret" }
  }
  override fun setAttachmentUnencryptedSecret(context: Context, secret: String?) {
    check(preferences.edit().putString(legacy, secret).commit()) { "Failed to persist legacy attachment secret" }
  }
}
