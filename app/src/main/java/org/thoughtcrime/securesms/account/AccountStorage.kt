package org.thoughtcrime.securesms.account

import android.content.Context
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
  }
}
