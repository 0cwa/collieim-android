package org.thoughtcrime.securesms.grouphub

import org.json.JSONArray
import org.json.JSONObject
import org.thoughtcrime.securesms.keyvalue.SignalStore

/** Device-local encrypted data, scoped to the account that created it. */
internal class GroupHubStore(
  private val accountId: String,
  private val currentAccountId: () -> String? = { SignalStore.account.aci?.toString() }
) {
  fun read(): List<GroupHub> = synchronized(lock) {
    checkCurrentAccount()
    readHubs(readAccounts())
  }

  fun save(hub: GroupHub, isEditing: Boolean) = synchronized(lock) {
    checkCurrentAccount()
    val accounts = readAccounts()
    val hubs = readHubs(accounts).toMutableList()
    val index = hubs.indexOfFirst { it.general == hub.general }
    if (isEditing) {
      check(index >= 0)
      hubs[index] = hub
    } else {
      if (index >= 0) return@synchronized
      hubs.add(hub)
    }
    writeHubs(accounts, hubs)
  }

  fun delete(general: String) = synchronized(lock) {
    checkCurrentAccount()
    val accounts = readAccounts()
    writeHubs(accounts, readHubs(accounts).filterNot { it.general == general })
  }

  private fun readAccounts(): JSONObject {
    val raw = SignalStore.misc.groupHubs ?: return JSONObject()
    val document = JSONObject(raw)
    val existingAccounts = document.optJSONObject("accounts")
    if (existingAccounts != null) return existingAccounts

    // Earlier draft builds wrote one account. Preserve its hubs when another account writes.
    return JSONObject().put(document.getString("account"), document.getJSONArray("hubs"))
  }

  private fun readHubs(accounts: JSONObject): List<GroupHub> {
    val values = accounts.optJSONArray(accountId) ?: return emptyList()
    return List(values.length()) { index ->
      val value = values.getJSONObject(index)
      val subgroups = value.getJSONArray("subgroups")
      GroupHub(
        name = value.getString("name"),
        general = value.getString("general"),
        subgroups = List(subgroups.length(), subgroups::getString)
      )
    }.distinctBy { it.general }
  }

  private fun writeHubs(accounts: JSONObject, hubs: List<GroupHub>) {
    if (hubs.isEmpty()) {
      accounts.remove(accountId)
    } else {
      val values = JSONArray()
      hubs.forEach { hub ->
        values.put(
          JSONObject()
            .put("name", hub.name)
            .put("general", hub.general)
            .put("subgroups", JSONArray(hub.subgroups))
        )
      }
      accounts.put(accountId, values)
    }
    checkCurrentAccount()
    SignalStore.misc.groupHubs = JSONObject().put("accounts", accounts).toString()
  }

  private fun checkCurrentAccount() {
    check(currentAccountId() == accountId)
  }

  private companion object {
    val lock = Any()
  }
}
