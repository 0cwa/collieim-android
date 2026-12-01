package org.thoughtcrime.securesms.grouphub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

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

  @Test(expected = IllegalArgumentException::class)
  fun generalCannotAlsoBeASubgroup() {
    GroupHub(name = "Fixture", general = "general", subgroups = listOf("general"))
  }
}
