package org.thoughtcrime.securesms.grouphub

import org.json.JSONArray
import org.json.JSONObject
import org.thoughtcrime.securesms.keyvalue.SignalStore

/** Device-local encrypted data, bound to the account that created it. */
internal class GroupHubStore(private val accountId: String) {
  fun read(): List<GroupHub> = synchronized(lock) { readLocked() }

  fun save(hub: GroupHub, isEditing: Boolean) = synchronized(lock) {
    val hubs = readLocked().toMutableList()
    val index = hubs.indexOfFirst { it.general == hub.general }
    if (isEditing) {
      check(index >= 0)
      hubs[index] = hub
    } else {
      if (index >= 0) return@synchronized
      hubs.add(hub)
    }
    writeLocked(hubs)
  }

  fun delete(general: String) = synchronized(lock) {
    writeLocked(readLocked().filterNot { it.general == general })
  }

  private fun readLocked(): List<GroupHub> {
    check(SignalStore.account.aci?.toString() == accountId)
    val raw = SignalStore.misc.groupHubs ?: return emptyList()
    val document = JSONObject(raw)
    if (document.getString("account") != accountId) return emptyList()
    val values = document.getJSONArray("hubs")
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

  private fun writeLocked(hubs: List<GroupHub>) {
    val values = JSONArray()
    hubs.forEach { hub ->
      values.put(
        JSONObject()
          .put("name", hub.name)
          .put("general", hub.general)
          .put("subgroups", JSONArray(hub.subgroups))
      )
    }
    check(SignalStore.account.aci?.toString() == accountId)
    SignalStore.misc.groupHubs = JSONObject().put("account", accountId).put("hubs", values).toString()
  }

  private companion object {
    val lock = Any()
  }
}
