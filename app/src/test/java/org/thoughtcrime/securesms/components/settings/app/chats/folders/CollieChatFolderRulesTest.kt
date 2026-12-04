/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.chats.folders

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieChatFacts.Kind

class CollieChatFolderRulesTest {

  private val family = "👨‍👩‍👧‍👦"

  @Test
  fun `blank folder name does not hide an unsaved direct-message rule`() {
    val original = ChatFolderRecord(id = 1, name = "Friends")
    val state = ChatFoldersSettingsState(
      originalFolder = ChatFolder(original),
      currentFolder = ChatFolder(original.copy(name = "", showIndividualChats = true))
    )
    assertTrue(state.hasUnsavedCollieRuleChanges())
    assertFalse(state.shouldInitializeFolder())
  }

  @Test
  fun `returning from chat selection preserves changed and invalid group drafts`() {
    val original = ChatFolderRecord(id = 1, name = "Small", showGroupChats = true, groupSizeRule = CollieGroupSizeRule(maxMembers = 6))
    val originalFolder = ChatFolder(original)
    val initial = ChatFoldersSettingsState(originalFolder = originalFolder, currentFolder = originalFolder, collieGroupRuleDraft = CollieGroupRuleDraft.from(original))
    assertTrue(initial.shouldInitializeFolder())
    val changed = initial.copy(currentFolder = ChatFolder(original.copy(groupSizeRule = CollieGroupSizeRule(maxMembers = 7))), collieGroupRuleDraft = CollieGroupRuleDraft(CollieGroupRuleDraft.Choice.SMALL, maxText = "7"))
    assertFalse(changed.shouldInitializeFolder())
    val invalid = initial.copy(collieGroupRuleDraft = CollieGroupRuleDraft(CollieGroupRuleDraft.Choice.SMALL, maxText = ""))
    assertFalse(invalid.shouldInitializeFolder())
    assertTrue(invalid.hasUnsavedCollieRuleChanges())
    assertTrue(ChatFoldersSettingsState().shouldInitializeFolder())
  }

  @Test
  fun `catch-all name keeps 31 characters and a family emoji intact`() {
    val name = "a".repeat(31) + family

    assertEquals(name, CollieCatchAllConfig.capCatchAllName(name))
    assertEquals(name, CollieCatchAllConfig(mode = CollieCatchAllMode.UNCATEGORIZED, customName = name).displayName("Other"))
  }

  @Test
  fun `catch-all name one character over the limit drops the whole emoji`() {
    val name = "a".repeat(32) + family

    assertEquals("a".repeat(32), CollieCatchAllConfig.capCatchAllName(name))
  }

  @Test
  fun `catch-all name never splits an emoji at the limit`() {
    val name = "a".repeat(31) + family + family

    assertEquals("a".repeat(31) + family, CollieCatchAllConfig.capCatchAllName(name))
  }

  @Test
  fun `blank catch-all name falls back to the default and trims`() {
    assertEquals("Other", CollieCatchAllConfig(customName = "   ").displayName("Other"))
    assertEquals("Later", CollieCatchAllConfig(customName = "  Later  ").displayName("Other"))
  }

  @Test
  fun `group size bounds are inclusive`() {
    val rule = CollieGroupSizeRule(minMembers = 3, maxMembers = 6)

    assertFalse(rule.accepts(2))
    assertTrue(rule.accepts(3))
    assertTrue(rule.accepts(6))
    assertFalse(rule.accepts(7))
  }

  @Test
  fun `max-only rule rejects unknown membership before comparing`() {
    assertFalse(CollieGroupSizeRule(maxMembers = 6).accepts(0))
    assertFalse(CollieGroupSizeRule(minMembers = null, maxMembers = null).accepts(0))
  }

  @Test
  fun `bounds are validated at save`() {
    assertNull(CollieGroupSizeRule.validate(2, 2))
    assertNull(CollieGroupSizeRule.validate(null, 6))
    assertEquals(CollieGroupSizeRule.Problem.BELOW_MINIMUM, CollieGroupSizeRule.validate(1, null))
    assertEquals(CollieGroupSizeRule.Problem.BELOW_MINIMUM, CollieGroupSizeRule.validate(null, 1))
    assertEquals(CollieGroupSizeRule.Problem.MIN_ABOVE_MAX, CollieGroupSizeRule.validate(7, 6))
  }

  @Test
  fun `empty custom range means all groups`() {
    val draft = CollieGroupRuleDraft(CollieGroupRuleDraft.Choice.CUSTOM)

    assertNull(draft.problem)
    val folder = draft.applyTo(ChatFolderRecord(groupSizeRule = CollieGroupSizeRule(maxMembers = 6)))
    assertTrue(folder.showGroupChats)
    assertNull(folder.groupSizeRule)
  }

  @Test
  fun `group choices map onto showGroups and the rule`() {
    val base = ChatFolderRecord(showGroupChats = true, groupSizeRule = CollieGroupSizeRule(maxMembers = 6))

    val none = CollieGroupRuleDraft(CollieGroupRuleDraft.Choice.NONE).applyTo(base)
    assertFalse(none.showGroupChats)
    assertNull(none.groupSizeRule)

    val all = CollieGroupRuleDraft(CollieGroupRuleDraft.Choice.ALL).applyTo(base)
    assertTrue(all.showGroupChats)
    assertNull(all.groupSizeRule)

    val small = CollieGroupRuleDraft().select(CollieGroupRuleDraft.Choice.SMALL)
    assertEquals(CollieGroupSizeRule(maxMembers = 6), small.applyTo(base.copy(showGroupChats = false)).groupSizeRule)
    assertTrue(small.applyTo(base.copy(showGroupChats = false)).showGroupChats)

    val large = CollieGroupRuleDraft().select(CollieGroupRuleDraft.Choice.LARGE)
    assertEquals(CollieGroupSizeRule(minMembers = 7), large.applyTo(base).groupSizeRule)

    assertEquals(CollieGroupRuleDraft.Choice.SMALL, CollieGroupRuleDraft.from(base).choice)
    assertEquals(CollieGroupRuleDraft.Choice.ALL, CollieGroupRuleDraft.from(base.copy(groupSizeRule = null)).choice)
    assertEquals(CollieGroupRuleDraft.Choice.CUSTOM, CollieGroupRuleDraft.from(base.copy(groupSizeRule = CollieGroupSizeRule(3, 9))).choice)
  }

  @Test
  fun `drafts with bad bounds report a problem`() {
    assertEquals(CollieGroupSizeRule.Problem.BELOW_MINIMUM, CollieGroupRuleDraft(CollieGroupRuleDraft.Choice.SMALL, maxText = "").problem)
    assertEquals(CollieGroupSizeRule.Problem.BELOW_MINIMUM, CollieGroupRuleDraft(CollieGroupRuleDraft.Choice.LARGE, minText = "1").problem)
    assertEquals(CollieGroupSizeRule.Problem.MIN_ABOVE_MAX, CollieGroupRuleDraft(CollieGroupRuleDraft.Choice.CUSTOM, minText = "8", maxText = "4").problem)
    assertNull(CollieGroupRuleDraft(CollieGroupRuleDraft.Choice.CUSTOM, minText = "4", maxText = "").problem)
  }

  @Test
  fun `exclusion beats a conflicting inclusion`() {
    val folder = ChatFolderRecord(id = 1, includedChats = listOf(5), excludedChats = listOf(5), showGroupChats = true)
    val chat = CollieChatFacts(5, 50, Kind.GROUP_V2, 4, isUnread = false, isMuted = false)

    assertFalse(CollieChatFolderEvaluator.matches(folder, chat))
  }

  @Test
  fun `inclusion overrides chat type and group size`() {
    val folder = ChatFolderRecord(id = 1, includedChats = listOf(5), groupSizeRule = CollieGroupSizeRule(maxMembers = 6), showGroupChats = true)

    assertTrue(CollieChatFolderEvaluator.matches(folder, CollieChatFacts(5, 50, Kind.GROUP_V2, 12, isUnread = false, isMuted = false)))
    assertTrue(CollieChatFolderEvaluator.matches(folder, CollieChatFacts(5, 50, Kind.GROUP_V2, 0, isUnread = false, isMuted = false)))
    assertTrue(CollieChatFolderEvaluator.matches(folder.copy(includedChats = listOf(6)), CollieChatFacts(6, 60, Kind.INDIVIDUAL, 0, isUnread = false, isMuted = false)))
  }

  @Test
  fun `unread-only folders do not categorize`() {
    val unread = ChatFolderRecord(id = 1, showUnread = true, showIndividualChats = true, showGroupChats = true)
    val direct = CollieChatFacts(7, 70, Kind.INDIVIDUAL, 0, isUnread = true, isMuted = false)

    assertTrue(CollieChatFolderEvaluator.matches(unread, direct))
    assertTrue(CollieChatFolderEvaluator.isUncategorized(direct, listOf(unread)))
  }

  @Test
  fun `muted chats a folder hides surface in the catch-all tab`() {
    val small = ChatFolderRecord(id = 1, showMutedChats = false, showGroupChats = true, groupSizeRule = CollieGroupSizeRule(maxMembers = 6))
    val nightShift = CollieChatFacts(9, 90, Kind.GROUP_V2, 4, isUnread = false, isMuted = true)

    assertFalse(CollieChatFolderEvaluator.matches(small, nightShift))
    assertTrue(CollieChatFolderEvaluator.matchesCatchAll(nightShift, listOf(small), CollieCatchAllConfig(mode = CollieCatchAllMode.UNCATEGORIZED)))
    assertTrue(CollieChatFolderEvaluator.matchesCatchAll(nightShift, listOf(small.copy(showMutedChats = true)), CollieCatchAllConfig()))
  }

  @Test
  fun `catch-all tab hides only when set to and empty`() {
    val tabs = listOf("Other", "Small", "Unread")
    val hiding = CollieCatchAllConfig(mode = CollieCatchAllMode.UNCATEGORIZED, hideWhenEmpty = true)

    assertEquals(listOf("Small", "Unread"), CollieChatFolderEvaluator.visibleTabs(tabs, { it == "Other" }, hiding, 0))
    assertEquals(tabs, CollieChatFolderEvaluator.visibleTabs(tabs, { it == "Other" }, hiding, 1))
    assertEquals(tabs, CollieChatFolderEvaluator.visibleTabs(tabs, { it == "Other" }, hiding.copy(hideWhenEmpty = false), 0))
    assertEquals(tabs, CollieChatFolderEvaluator.visibleTabs(tabs, { it == "Other" }, CollieCatchAllConfig(), 0))
  }

  @Test
  fun `a hidden selected tab falls back to the first visible tab`() {
    val visible = listOf(2L, 3L)

    assertEquals(2L, CollieChatFolderEvaluator.selectTab(visible, 1L) { it })
    assertEquals(3L, CollieChatFolderEvaluator.selectTab(visible, 3L) { it })
    assertNull(CollieChatFolderEvaluator.selectTab(emptyList<Long>(), 1L) { it })
  }
}
