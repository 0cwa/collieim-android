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
