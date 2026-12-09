package org.thoughtcrime.securesms.grouphub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.signal.core.models.recipients.RecipientId

class GroupHubTest {
  @Test
  fun composeUsesOnlyChosenEntriesAndSuppliedLinks() {
    val message = composeGroupHubDirectory(
      "Group directory",
      selected = listOf("hiking", "coffee"),
      linkSelections = listOf("hiking"),
      available = mapOf(
        "omitted" to GroupHubDirectoryEntry("Book Swap", "https://signal.group/#omitted"),
        "coffee" to GroupHubDirectoryEntry("Coffee", "https://signal.group/#withheld"),
        "hiking" to GroupHubDirectoryEntry("Hiking", "https://signal.group/#fixture")
      )
    )

    assertEquals("Group directory\n\nHiking\nhttps://signal.group/#fixture\n\nCoffee", message)
  }

  @Test
  fun groupNameCannotIntroduceDirectoryLines() {
    val message = composeGroupHubDirectory(
      "Group directory",
      selected = listOf("fixture"),
      linkSelections = emptyList(),
      available = mapOf("fixture" to GroupHubDirectoryEntry("Hiking\nCoffee", null))
    )

    assertEquals("Group directory\n\nHiking Coffee", message)
  }

  @Test
  fun unavailableEntryOrDisabledLinkRequiresNewSelection() {
    val directory = mapOf("hiking" to GroupHubDirectoryEntry("Hiking", null))
    assertNull(composeGroupHubDirectory("Group directory", listOf("missing"), emptyList(), directory))
    assertNull(composeGroupHubDirectory("Group directory", listOf("hiking"), listOf("hiking"), directory))
    assertNull(composeGroupHubDirectory("Group directory", emptyList(), emptyList(), directory))
  }

  @Test
  fun stagingRequiresAStoredHubWithEveryPreviewedGroup() {
    val selected = listOf("one", "two")
    val hub = GroupHub(name = "Fixture", general = "general", subgroups = selected + "unselected")

    assertTrue(hub.copy(subgroups = selected + "changed-unselected").containsDirectorySelection(selected))
    assertFalse(hub.copy(subgroups = listOf("one", "unselected")).containsDirectorySelection(selected))
    assertFalse(null.containsDirectorySelection(selected))
  }

  @Test(expected = IllegalArgumentException::class)
  fun generalCannotAlsoBeASubgroup() {
    GroupHub(name = "Fixture", general = "general", subgroups = listOf("general"))
  }

  @Test
  fun summarizeRoomUnreadHandlesNumericOverflowForcedUnreadAndPrecedence() {
    val read = summarizeRoomUnread(unreadCount = 0, isForcedUnread = false)
    assertFalse(read.hasUnread)
    assertFalse(read.hasMarkedUnread)
    assertNull(read.formattedCount())

    val numeric = summarizeRoomUnread(unreadCount = 5, isForcedUnread = false)
    assertTrue(numeric.hasUnread)
    assertFalse(numeric.hasMarkedUnread)
    assertEquals("5", numeric.formattedCount())

    val boundary = summarizeRoomUnread(unreadCount = 99, isForcedUnread = false)
    assertEquals("99", boundary.formattedCount())

    val overflow = summarizeRoomUnread(unreadCount = 100, isForcedUnread = false)
    assertEquals("99+", overflow.formattedCount())

    val forcedOnly = summarizeRoomUnread(unreadCount = 0, isForcedUnread = true)
    assertTrue(forcedOnly.hasUnread)
    assertTrue(forcedOnly.hasMarkedUnread)
    assertNull(forcedOnly.formattedCount())

    val numericWinsOverForced = summarizeRoomUnread(unreadCount = 3, isForcedUnread = true)
    assertTrue(numericWinsOverForced.hasUnread)
    assertFalse(numericWinsOverForced.hasMarkedUnread)
    assertEquals("3", numericWinsOverForced.formattedCount())

    val negativeClamped = summarizeRoomUnread(unreadCount = -4, isForcedUnread = true)
    assertEquals(0, negativeClamped.unreadCount)
    assertTrue(negativeClamped.hasMarkedUnread)
  }

  @Test
  fun summarizeHubUnreadAggregatesGeneralAndSubgroups() {
    val hub = GroupHub(
      name = "Neighborhood",
      general = "general",
      subgroups = listOf("hiking", "coffee", "missing")
    )

    val combinedNumeric = summarizeHubUnread(
      hub,
      mapOf(
        "general" to chat("general", "General", unreadCount = 2),
        "hiking" to chat("hiking", "Hiking", unreadCount = 4),
        "coffee" to chat("coffee", "Coffee", isForcedUnread = true)
      )
    )
    assertEquals(6, combinedNumeric.unreadCount)
    assertFalse(combinedNumeric.hasMarkedUnread)
    assertEquals("6", combinedNumeric.formattedCount())

    val overflowSum = summarizeHubUnread(
      hub,
      mapOf(
        "general" to chat("general", "General", unreadCount = 60),
        "hiking" to chat("hiking", "Hiking", unreadCount = 45)
      )
    )
    assertEquals(105, overflowSum.unreadCount)
    assertEquals("99+", overflowSum.formattedCount())

    val forcedSubgroupDot = summarizeHubUnread(
      hub,
      mapOf(
        "general" to chat("general", "General"),
        "hiking" to chat("hiking", "Hiking", isForcedUnread = true)
      )
    )
    assertEquals(0, forcedSubgroupDot.unreadCount)
    assertTrue(forcedSubgroupDot.hasMarkedUnread)
    assertTrue(forcedSubgroupDot.hasUnread)
    assertNull(forcedSubgroupDot.formattedCount())

    val forcedGeneralDot = summarizeHubUnread(
      hub,
      mapOf(
        "general" to chat("general", "General", isForcedUnread = true),
        "hiking" to chat("hiking", "Hiking")
      )
    )
    assertTrue(forcedGeneralDot.hasMarkedUnread)

    val allRead = summarizeHubUnread(
      hub,
      mapOf(
        "general" to chat("general", "General"),
        "hiking" to chat("hiking", "Hiking")
      )
    )
    assertFalse(allRead.hasUnread)
  }

  @Test
  fun resolvedRoomCountCountsOnlyAvailableSubgroups() {
    val hub = GroupHub(
      name = "Neighborhood",
      general = "general",
      subgroups = listOf("hiking", "coffee", "left-group")
    )
    val chats = mapOf(
      "general" to chat("general", "General"),
      "hiking" to chat("hiking", "Hiking"),
      "coffee" to chat("coffee", "Coffee")
    )

    assertEquals(2, resolvedRoomCount(hub, chats))
    assertEquals(0, resolvedRoomCount(hub.copy(subgroups = listOf("left-group")), chats))
  }

  @Test
  fun filterGroupHubChatsMatchesCaseInsensitivelyAndUsesUnnamedFallback() {
    val chats = listOf(
      chat("1", "Neighborhood General"),
      chat("2", "Trail Cleanup"),
      chat("3", null),
      chat("4", "   ")
    )

    assertEquals(chats, filterGroupHubChats(chats, "", "Unnamed group"))
    assertEquals(chats, filterGroupHubChats(chats, "   ", "Unnamed group"))
    assertEquals(listOf(chats[1]), filterGroupHubChats(chats, "  cleanup ", "Unnamed group"))
    assertEquals(listOf(chats[2], chats[3]), filterGroupHubChats(chats, "unnamed", "Unnamed group"))
    assertTrue(filterGroupHubChats(chats, "nonexistent", "Unnamed group").isEmpty())
  }

  private fun chat(
    id: String,
    name: String?,
    unreadCount: Int = 0,
    isForcedUnread: Boolean = false
  ): GroupHubChat {
    return GroupHubChat(
      id = id,
      recipientId = RecipientId.from(id.hashCode().toLong().let { if (it == 0L) 1L else it }),
      threadId = 1L,
      name = name,
      canBeGeneral = true,
      canPost = true,
      inviteLink = null,
      unreadCount = unreadCount,
      isForcedUnread = isForcedUnread
    )
  }
}
