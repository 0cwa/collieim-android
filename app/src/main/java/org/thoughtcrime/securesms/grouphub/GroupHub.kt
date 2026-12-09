package org.thoughtcrime.securesms.grouphub

/** Device-local references to existing groups. No invite links are stored here. */
internal data class GroupHub(
  val name: String,
  val general: String,
  val subgroups: List<String>
) {
  init {
    require(name.isNotBlank())
    require(general.isNotBlank())
    require(general !in subgroups)
    require(subgroups.distinct() == subgroups)
  }
}

internal fun GroupHub?.containsDirectorySelection(selected: List<String>): Boolean {
  return this != null && subgroups.containsAll(selected)
}

internal data class GroupHubDirectoryEntry(val name: String, val inviteLink: String?)

internal data class GroupHubUnreadSummary(
  val unreadCount: Int,
  val hasMarkedUnread: Boolean
) {
  val hasUnread: Boolean
    get() = unreadCount > 0 || hasMarkedUnread

  fun formattedCount(): String? = when {
    unreadCount > 99 -> "99+"
    unreadCount > 0 -> unreadCount.toString()
    else -> null
  }
}

internal fun summarizeRoomUnread(unreadCount: Int, isForcedUnread: Boolean): GroupHubUnreadSummary {
  val count = unreadCount.coerceAtLeast(0)
  return GroupHubUnreadSummary(
    unreadCount = count,
    hasMarkedUnread = isForcedUnread && count <= 0
  )
}

internal fun summarizeHubUnread(hub: GroupHub, chatById: Map<String, GroupHubChat>): GroupHubUnreadSummary {
  val rooms = listOfNotNull(chatById[hub.general]) + hub.subgroups.mapNotNull(chatById::get)
  val totalUnread = rooms.fold(0) { acc, chat ->
    val add = chat.unreadCount.coerceAtLeast(0)
    if (Int.MAX_VALUE - acc < add) Int.MAX_VALUE else acc + add
  }
  val hasMarkedUnread = totalUnread == 0 && rooms.any { it.isForcedUnread }
  return GroupHubUnreadSummary(
    unreadCount = totalUnread,
    hasMarkedUnread = hasMarkedUnread
  )
}

internal fun resolvedRoomCount(hub: GroupHub, chatById: Map<String, GroupHubChat>): Int {
  return hub.subgroups.count { it in chatById }
}

internal fun filterGroupHubChats(
  chats: List<GroupHubChat>,
  query: String,
  unnamedFallback: String
): List<GroupHubChat> {
  val trimmed = query.trim()
  if (trimmed.isEmpty()) return chats
  return chats.filter { chat ->
    val displayName = chat.name?.takeIf(String::isNotBlank) ?: unnamedFallback
    displayName.contains(trimmed, ignoreCase = true)
  }
}

/**
 * A selected link that was since disabled or an entry that vanished requires a fresh selection.
 * Resolve only explicit choices, in the order shown in the hub.
 */
internal fun composeGroupHubDirectory(
  heading: String,
  selected: List<String>,
  linkSelections: Collection<String>,
  available: Map<String, GroupHubDirectoryEntry>
): String? {
  if (selected.isEmpty()) return null
  val entries = selected.map { id ->
    val entry = available[id] ?: return null
    if (id in linkSelections) {
      if (entry.inviteLink == null) return null
      entry
    } else {
      entry.copy(inviteLink = null)
    }
  }
  return buildString {
    appendLine(heading)
    entries.forEach { entry ->
      appendLine()
      append(entry.name.replace(nonPrintingCharacters, " ").trim())
      entry.inviteLink?.let {
        appendLine()
        append(it)
      }
      appendLine()
    }
  }.trimEnd()
}

private val nonPrintingCharacters = Regex("[\\p{Cc}\\p{Zl}\\p{Zp}\u202A-\u202E\u2066-\u2069]")
