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
import java.io.File

/** Storage locations for the currently supported, legacy account only.
 *
 * This does not isolate preferences, secrets, or process state. Do not use it to
 * select another account until those dependencies are account-bound as well.
 */
class AccountStorage private constructor(private val context: Context) {
  val databaseName: String = SignalDatabase.DATABASE_NAME

  fun databaseFile(): File = context.getDatabasePath(databaseName)

  fun attachmentDirectory(): File = context.getDir("parts", Context.MODE_PRIVATE)

  companion object {
    fun legacy(context: Context): AccountStorage = AccountStorage(context)

    private var legacyOwner: OwnedPreferences? = null

    @JvmStatic
    @Synchronized
    fun getLegacySecurePreferences(context: Context): SharedPreferences {
      return (legacyOwner ?: createLegacyOwner(context).also { legacyOwner = it }).preferences
    }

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
      return OwnedPreferences(preferences, KeystoreDatabaseSecretSealer).also { owner ->
        DatabaseSecretProvider.bindLegacyOwner { caller ->
          owner.secretLifetime.getOrCreateDatabaseSecret {
            SignalDatabase.databaseFileExists(context) || KeyValueDatabase.exists(context) ||
              SignalDatabase.databaseFileExists(caller) || KeyValueDatabase.exists(caller) ||
              DatabaseSecretProvider.existingDatabaseCheck(caller)
          }
        }
      }
    }
  }
}

/** The lifetime always reads the preferences held by this same owner. */
internal class OwnedPreferences(val preferences: SharedPreferences, sealer: DatabaseSecretSealer) {
  val secretLifetime = DatabaseSecretLifetime(PreferenceDatabaseSecretStore(preferences), { error("Context required") }, sealer)
}
