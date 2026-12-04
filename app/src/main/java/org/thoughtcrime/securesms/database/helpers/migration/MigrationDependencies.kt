package org.thoughtcrime.securesms.database.helpers.migration

import android.app.Application
import android.content.SharedPreferences
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.signal.storage.keyvalue.KeyValueDatabase
import org.thoughtcrime.securesms.account.AccountStorage

/** Storage accessed while upgrading a main database. Access is lazy to preserve migration ordering. */
interface MigrationDependencies {
  fun preferences(context: Application): SharedPreferences
  fun keyValueExists(context: Application): Boolean
  fun keyValueDatabase(context: Application): SQLiteDatabase
}

object LegacyMigrationDependencies : MigrationDependencies {
  override fun preferences(context: Application): SharedPreferences = AccountStorage.getLegacySecurePreferences(context)
  override fun keyValueExists(context: Application): Boolean = KeyValueDatabase.exists(context)
  override fun keyValueDatabase(context: Application): SQLiteDatabase = AccountStorage.getLegacyKeyValueDatabase(context).readableDatabase
}
