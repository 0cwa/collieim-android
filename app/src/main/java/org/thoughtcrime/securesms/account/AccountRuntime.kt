package org.thoughtcrime.securesms.account

import android.app.Application
import org.signal.core.util.crypto.AttachmentSecret
import org.signal.storage.database.DatabaseSecret
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.keyvalue.SignalStore
import java.util.UUID

/** The only supported runtime today. This does not implement account lock or teardown. */
internal class AccountRuntime(private val owner: OwnedPreferences) {
  val id: String = synchronized(owner) {
    val preferences = owner.preferences
    val key = "collie.account.runtime_id"
    preferences.getString(key, null)?.also { UUID.fromString(it) } ?: UUID.randomUUID().toString().also {
      check(preferences.edit().putString(key, it).commit()) { "Could not persist account identity" }
    }
  }

  fun signalStore(application: Application): SignalStore = owner.signalStore(application)

  fun database(application: Application, secret: DatabaseSecret, attachment: AttachmentSecret): SignalDatabase =
    SignalDatabase(application, secret, attachment, AccountStorage.legacy(application).databaseName)

  fun acceptsMessage(application: Application, boundId: String?, destination: String): Boolean {
    val account = signalStore(application).accountValues
    return acceptsMessage(id, boundId, destination, account.aci?.toString(), account.pni?.toString())
  }

  companion object {
    // Missing IDs are permitted only for pre-existing jobs while this is the sole runtime.
    internal fun acceptsMessage(id: String, boundId: String?, destination: String, aci: String?, pni: String?): Boolean =
      (boundId == null || boundId == id) && (destination == aci || destination == pni)
  }
}
