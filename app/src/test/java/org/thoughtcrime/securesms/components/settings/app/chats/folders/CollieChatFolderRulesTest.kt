/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.chats.folders

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.signal.storage.keyvalue.KeyValueDataSet
import org.signal.storage.keyvalue.KeyValuePersistenceException
import org.signal.storage.keyvalue.KeyValuePersistentStorage
import org.signal.storage.keyvalue.KeyValueStore
import org.thoughtcrime.securesms.collie.criteria.ChatType
import org.thoughtcrime.securesms.collie.criteria.CollieCriteriaSpec
import org.thoughtcrime.securesms.collie.criteria.CriteriaCondition
import org.thoughtcrime.securesms.collie.criteria.CriteriaDomain
import org.thoughtcrime.securesms.collie.criteria.CriteriaField
import org.thoughtcrime.securesms.collie.criteria.CriteriaOperator
import org.thoughtcrime.securesms.collie.criteria.CriteriaValue
import org.thoughtcrime.securesms.collie.criteria.MatchGroup
import org.thoughtcrime.securesms.collie.criteria.SortDirection
import org.thoughtcrime.securesms.collie.criteria.SortKey
import org.thoughtcrime.securesms.collie.criteria.SortSpec
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieChatFacts.Kind
import org.thoughtcrime.securesms.conversationlist.AddToFolderBottomSheet
import org.thoughtcrime.securesms.conversationlist.hasAdvancedCriteria
import org.thoughtcrime.securesms.conversationlist.isThreadListAlreadyAdded
import org.thoughtcrime.securesms.database.CollieChatFolderSql
import org.thoughtcrime.securesms.database.DatabaseObserver
import org.thoughtcrime.securesms.database.ThreadTable
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.keyvalue.CollieChatFolderValues
import org.thoughtcrime.securesms.keyvalue.SignalStore
import java.util.concurrent.Executor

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

  @Test
  fun `countGraphemes counts multi-codepoint emoji as one character`() {
    assertEquals(0, CollieCatchAllConfig.countGraphemes(""))
    assertEquals(5, CollieCatchAllConfig.countGraphemes("Later"))
    assertEquals(1, CollieCatchAllConfig.countGraphemes(family))
    assertEquals(32, CollieCatchAllConfig.countGraphemes("a".repeat(31) + family))
  }

  @Test
  fun `isUnreadOnlyCriteria mirrors Desktop unread triage detection`() {
    val unreadGroup = CollieCriteriaSpec(
      domain = CriteriaDomain.CHAT,
      matchGroups = listOf(MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_IS_UNREAD, CriteriaOperator.IS_TRUE))))
    )
    val mentionGroup = CollieCriteriaSpec(
      domain = CriteriaDomain.CHAT,
      matchGroups = listOf(MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_HAS_UNREAD_MENTION, CriteriaOperator.IS_TRUE))))
    )
    val exceptRead = CollieCriteriaSpec(
      domain = CriteriaDomain.CHAT,
      matchGroups = listOf(MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TYPE, CriteriaOperator.IS, CriteriaValue.Text(ChatType.GROUP))))),
      except = listOf(CriteriaCondition(CriteriaField.CHAT_IS_UNREAD, CriteriaOperator.IS_FALSE))
    )
    val mixed = CollieCriteriaSpec(
      domain = CriteriaDomain.CHAT,
      matchGroups = listOf(
        MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_IS_UNREAD, CriteriaOperator.IS_TRUE))),
        MatchGroup("g2", listOf(CriteriaCondition(CriteriaField.CHAT_TYPE, CriteriaOperator.IS, CriteriaValue.Text(ChatType.GROUP))))
      )
    )

    assertTrue(CollieChatFolderEvaluator.isUnreadOnlyCriteria(unreadGroup))
    assertTrue(CollieChatFolderEvaluator.isUnreadOnlyCriteria(mentionGroup))
    assertTrue(CollieChatFolderEvaluator.isUnreadOnlyCriteria(exceptRead))
    assertFalse(CollieChatFolderEvaluator.isUnreadOnlyCriteria(mixed))
    assertFalse(CollieChatFolderEvaluator.isUnreadOnlyCriteria(CollieCriteriaSpec.empty(CriteriaDomain.CHAT)))
  }

  @Test
  fun `isReadyCriteria rejects empty groups and incomplete conditions`() {
    val empty = CollieCriteriaSpec.empty(CriteriaDomain.CHAT)
    val onlyAlwaysInclude = empty.copy(alwaysIncludeIds = listOf("1"))
    val emptyGroup = CollieCriteriaSpec(domain = CriteriaDomain.CHAT, matchGroups = listOf(MatchGroup("g1", emptyList())))
    val incompleteTitle = CollieCriteriaSpec(
      domain = CriteriaDomain.CHAT,
      matchGroups = listOf(MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TITLE, CriteriaOperator.CONTAINS, CriteriaValue.Text("")))))
    )
    val valid = CollieCriteriaSpec(
      domain = CriteriaDomain.CHAT,
      matchGroups = listOf(MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TITLE, CriteriaOperator.CONTAINS, CriteriaValue.Text("Book")))))
    )

    assertFalse(CollieChatFolderEvaluator.isReadyCriteria(empty))
    assertTrue(CollieChatFolderEvaluator.isReadyCriteria(onlyAlwaysInclude))
    assertFalse(CollieChatFolderEvaluator.isReadyCriteria(emptyGroup))
    assertFalse(CollieChatFolderEvaluator.isReadyCriteria(incompleteTitle))
    assertTrue(CollieChatFolderEvaluator.isReadyCriteria(valid))
  }

  @Test
  fun `criteria evaluation attaches folder exceptions, visibility, and folder cycles`() {
    val folderAId = ChatFolderId.generate()
    val folderBId = ChatFolderId.generate()
    val titleCriteria = CollieCriteriaSpec(
      domain = CriteriaDomain.CHAT,
      matchGroups = listOf(MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TITLE, CriteriaOperator.CONTAINS, CriteriaValue.Text("Book")))))
    )
    val folderA = ChatFolderRecord(
      id = 1,
      name = "Books",
      chatFolderId = folderAId,
      includedChats = listOf(2L),
      excludedChats = listOf(3L),
      showMutedChats = false,
      criteria = titleCriteria
    )
    val folderB = ChatFolderRecord(
      id = 2,
      name = "Derived",
      chatFolderId = folderBId,
      criteria = CollieCriteriaSpec(
        domain = CriteriaDomain.CHAT,
        matchGroups = listOf(
          MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_IN_FOLDER, CriteriaOperator.HAS_ANY, CriteriaValue.TextList(listOf(folderAId.toString())))))
        )
      )
    )
    val bookClub = CollieChatFacts(1L, 10L, Kind.GROUP_V2, 6, isUnread = false, isMuted = false, title = "Book club")
    val alwaysIncluded = CollieChatFacts(2L, 20L, Kind.INDIVIDUAL, 0, isUnread = false, isMuted = false, title = "Dana")
    val alwaysExcluded = CollieChatFacts(3L, 30L, Kind.GROUP_V2, 6, isUnread = false, isMuted = false, title = "Bookworm")
    val mutedBook = CollieChatFacts(4L, 40L, Kind.GROUP_V2, 6, isUnread = false, isMuted = true, title = "Book quiet")
    val allFolders = listOf(folderA, folderB)

    assertTrue(CollieChatFolderEvaluator.matches(folderA, bookClub, allFolders))
    assertTrue(CollieChatFolderEvaluator.matches(folderA, alwaysIncluded, allFolders))
    assertFalse(CollieChatFolderEvaluator.matches(folderA, alwaysExcluded, allFolders))
    assertFalse(CollieChatFolderEvaluator.matches(folderA, mutedBook, allFolders))
    assertTrue(CollieChatFolderEvaluator.matches(folderB, bookClub, allFolders))
    assertFalse(CollieChatFolderEvaluator.matches(folderB, mutedBook, allFolders))

    // Self-referential cycle fails closed without stack overflow.
    val cyclic = folderA.copy(
      criteria = CollieCriteriaSpec(
        domain = CriteriaDomain.CHAT,
        matchGroups = listOf(MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_IN_FOLDER, CriteriaOperator.HAS_ANY, CriteriaValue.TextList(listOf(folderAId.toString()))))))
      )
    )
    assertFalse(CollieChatFolderEvaluator.matches(cyclic, bookClub, listOf(cyclic)))
  }

  @Test
  fun `criteria changes mark state unsaved and gate save readiness`() {
    mockkObject(CollieFlags)
    try {
      every { CollieFlags.smartChatTabs } returns true
      every { CollieFlags.criteriaRuleBuilder } returns true

      val original = ChatFolderRecord(id = 1, name = "Work", showGroupChats = true)
      val emptyCriteria = CollieCriteriaSpec.empty(CriteriaDomain.CHAT)
      val validCriteria = CollieCriteriaSpec(
        domain = CriteriaDomain.CHAT,
        matchGroups = listOf(MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TYPE, CriteriaOperator.IS, CriteriaValue.Text(ChatType.GROUP)))))
      )

      val enteredEmpty = ChatFoldersSettingsState(
        originalFolder = ChatFolder(original),
        currentFolder = ChatFolder(original.copy(criteria = emptyCriteria)),
        collieGroupRuleDraft = CollieGroupRuleDraft.from(original)
      )
      assertTrue(enteredEmpty.hasUnsavedCollieRuleChanges())
      assertTrue(enteredEmpty.hasCollieRuleProblem())
      assertFalse(enteredEmpty.shouldInitializeFolder())

      val enteredValid = enteredEmpty.copy(currentFolder = ChatFolder(original.copy(criteria = validCriteria)))
      assertTrue(enteredValid.hasUnsavedCollieRuleChanges())
      assertFalse(enteredValid.hasCollieRuleProblem())
    } finally {
      unmockkObject(CollieFlags)
    }
  }

  @Test
  fun `rules store round-trips criteria JSON, strips exceptions, and reads legacy overlays`() {
    val folderId = ChatFolderId.generate()
    var storedJson: String? = null
    val values = mockk<CollieChatFolderValues>(relaxed = true)
    every { values.overlayJson } answers { storedJson }
    every { values.overlayJson = any() } answers { storedJson = firstArg() }

    mockkObject(SignalStore, AppDependencies)
    mockkStatic(SignalStore::class, AppDependencies::class)
    try {
      every { SignalStore.collieChatFolders } returns values
      every { AppDependencies.databaseObserver } returns mockk(relaxed = true)

      val spec = CollieCriteriaSpec(
        domain = CriteriaDomain.CHAT,
        matchGroups = listOf(MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TITLE, CriteriaOperator.CONTAINS, CriteriaValue.Text("Book"))))),
        alwaysIncludeIds = listOf("10"),
        alwaysExcludeIds = listOf("20"),
        sort = SortSpec(SortKey.ALPHABETICAL.wire, SortDirection.ASC, pinnedFirst = true)
      )
      CollieChatFolderRulesStore.setFolderRules(folderId, CollieGroupSizeRule(maxMembers = 6), spec)

      assertEquals(spec.copy(alwaysIncludeIds = emptyList(), alwaysExcludeIds = emptyList()), CollieChatFolderRulesStore.criteria(folderId))
      assertEquals(CollieGroupSizeRule(maxMembers = 6), CollieChatFolderRulesStore.groupSizeRule(folderId))

      // Clearing groupSizeRule preserves criteria; pruning drops both.
      CollieChatFolderRulesStore.setGroupSizeRule(folderId, null)
      assertNull(CollieChatFolderRulesStore.groupSizeRule(folderId))
      assertEquals(spec.copy(alwaysIncludeIds = emptyList(), alwaysExcludeIds = emptyList()), CollieChatFolderRulesStore.criteria(folderId))

      CollieChatFolderRulesStore.prune(folderId)
      assertNull(CollieChatFolderRulesStore.criteria(folderId))
      assertNull(CollieChatFolderRulesStore.groupSizeRule(folderId))

      // Legacy overlay JSON without a "criteria" key still decodes cleanly.
      storedJson = """{"catchAll":{"mode":"all","customName":"","hideWhenEmpty":true},"hasUsedUncategorized":false,"folders":{"$folderId":{"groupSizeRule":{"maxMembers":6}}}}"""
      assertEquals(CollieGroupSizeRule(maxMembers = 6), CollieChatFolderRulesStore.groupSizeRule(folderId))
      assertNull(CollieChatFolderRulesStore.criteria(folderId))
    } finally {
      unmockkStatic(SignalStore::class, AppDependencies::class)
      unmockkObject(SignalStore, AppDependencies)
    }
  }

  @Test
  fun `matches overload with prebuilt FolderResolver evaluates chat inFolder and countMatches reuses it`() {
    val folderAId = ChatFolderId.generate()
    val folderBId = ChatFolderId.generate()
    val folderA = ChatFolderRecord(
      id = 1,
      name = "Books",
      chatFolderId = folderAId,
      criteria = CollieCriteriaSpec(
        domain = CriteriaDomain.CHAT,
        matchGroups = listOf(MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TITLE, CriteriaOperator.CONTAINS, CriteriaValue.Text("Book")))))
      )
    )
    val folderB = ChatFolderRecord(
      id = 2,
      name = "Derived",
      chatFolderId = folderBId,
      criteria = CollieCriteriaSpec(
        domain = CriteriaDomain.CHAT,
        matchGroups = listOf(MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_IN_FOLDER, CriteriaOperator.HAS_ANY, CriteriaValue.TextList(listOf(folderAId.toString()))))))
      )
    )
    val bookClub = CollieChatFacts(1L, 10L, Kind.GROUP_V2, 6, isUnread = false, isMuted = false, title = "Book club")
    val dana = CollieChatFacts(2L, 20L, Kind.INDIVIDUAL, 0, isUnread = false, isMuted = false, title = "Dana")

    val allFolders = listOf(folderA, folderB)
    val resolver = CollieChatFolderEvaluator.folderResolver(allFolders)
    assertTrue(CollieChatFolderEvaluator.matches(folderB, bookClub, resolver))
    assertFalse(CollieChatFolderEvaluator.matches(folderB, dana, resolver))

    val count = CollieChatFolderEvaluator.countMatches(folderB, listOf(bookClub, dana), allFolders)
    assertEquals(CollieChatFolderEvaluator.MatchCount(direct = 0, groups = 1, other = 0), count)
  }

  @Test
  fun `catchAllQuery unions criteria folder thread IDs into one NOT IN clause alongside legacy folders`() {
    mockkObject(CollieFlags, CollieChatFolderRulesStore)
    try {
      every { CollieFlags.smartChatTabs } returns true
      every { CollieFlags.criteriaRuleBuilder } returns true
      every { CollieChatFolderRulesStore.catchAll() } returns CollieCatchAllConfig(mode = CollieCatchAllMode.UNCATEGORIZED)

      val books = ChatFolderRecord(
        id = 1,
        name = "Books",
        criteria = CollieCriteriaSpec(
          domain = CriteriaDomain.CHAT,
          matchGroups = listOf(MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TITLE, CriteriaOperator.CONTAINS, CriteriaValue.Text("Book")))))
        )
      )
      val groups = ChatFolderRecord(
        id = 2,
        name = "Groups",
        criteria = CollieCriteriaSpec(
          domain = CriteriaDomain.CHAT,
          matchGroups = listOf(MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TYPE, CriteriaOperator.IS, CriteriaValue.Text(ChatType.GROUP)))))
        )
      )
      val legacy = ChatFolderRecord(id = 3, name = "Legacy DMs", showIndividualChats = true)

      val facts = listOf(
        CollieChatFacts(10L, 100L, Kind.GROUP_V2, 5, isUnread = false, isMuted = false, title = "Book club"),
        CollieChatFacts(20L, 200L, Kind.GROUP_V2, 8, isUnread = false, isMuted = false, title = "Family"),
        CollieChatFacts(30L, 300L, Kind.INDIVIDUAL, 0, isUnread = false, isMuted = false, title = "Dana")
      )

      var factsLoadCount = 0
      val sql = CollieChatFolderSql.catchAllQuery(
        allFolders = listOf(books, groups, legacy),
        factsProvider = {
          factsLoadCount++
          facts
        },
        folderQuery = { "AND (legacy_${it.id})" }
      )

      assertEquals(1, factsLoadCount)
      assertEquals(
        "AND (${ThreadTable.TABLE_NAME}.${ThreadTable.ID} NOT IN (10,20)) AND NOT COALESCE((1 AND (legacy_3)), 0)",
        sql
      )

      // When criteria folders match zero chats, no NOT IN clause is emitted.
      val emptyCriteriaSql = CollieChatFolderSql.catchAllQuery(
        allFolders = listOf(books, legacy),
        factsProvider = { listOf(facts.last()) },
        folderQuery = { "AND (legacy_${it.id})" }
      )
      assertEquals("AND NOT COALESCE((1 AND (legacy_3)), 0)", emptyCriteriaSql)
    } finally {
      unmockkObject(CollieFlags, CollieChatFolderRulesStore)
    }
  }

  @Test
  fun `orderBy LAST_ACTIVITY ASC guards null and non-positive dates with COALESCE`() {
    mockkObject(CollieFlags)
    try {
      every { CollieFlags.smartChatTabs } returns true
      every { CollieFlags.criteriaRuleBuilder } returns true

      val ascSpec = CollieCriteriaSpec(
        domain = CriteriaDomain.CHAT,
        sort = SortSpec(SortKey.LAST_ACTIVITY.wire, SortDirection.ASC, pinnedFirst = true)
      )
      val descSpec = ascSpec.copy(sort = SortSpec(SortKey.LAST_ACTIVITY.wire, SortDirection.DESC, pinnedFirst = true))

      val ascOrder = CollieChatFolderSql.orderBy(ascSpec)
      assertEquals(
        "CASE WHEN COALESCE(${ThreadTable.TABLE_NAME}.${ThreadTable.DATE}, 0) <= 0 THEN 1 ELSE 0 END ASC, ${ThreadTable.TABLE_NAME}.${ThreadTable.DATE} ASC, ${ThreadTable.TABLE_NAME}.${ThreadTable.ID} ASC",
        ascOrder
      )
      assertNull(CollieChatFolderSql.orderBy(descSpec))
    } finally {
      unmockkObject(CollieFlags)
    }
  }

  @Test
  fun `isPinnedFirstDisabled honors flags, folder type, and sort pinnedFirst`() {
    mockkObject(CollieFlags)
    try {
      every { CollieFlags.smartChatTabs } returns true
      every { CollieFlags.criteriaRuleBuilder } returns true

      val criteriaPinnedFalse = CollieCriteriaSpec(
        domain = CriteriaDomain.CHAT,
        sort = SortSpec(SortKey.ALPHABETICAL.wire, SortDirection.ASC, pinnedFirst = false)
      )
      val criteriaPinnedTrue = criteriaPinnedFalse.copy(
        sort = SortSpec(SortKey.ALPHABETICAL.wire, SortDirection.ASC, pinnedFirst = true)
      )

      val customDisabled = ChatFolderRecord(id = 1, name = "Alpha", criteria = criteriaPinnedFalse)
      val customEnabled = ChatFolderRecord(id = 2, name = "Alpha Pinned", criteria = criteriaPinnedTrue)
      val customNoCriteria = ChatFolderRecord(id = 3, name = "Simple")
      val allChats = ChatFolderRecord(id = 4, name = "All", folderType = ChatFolderRecord.FolderType.ALL, criteria = criteriaPinnedFalse)

      assertTrue(CollieChatFolderSql.isPinnedFirstDisabled(customDisabled))
      assertFalse(CollieChatFolderSql.isPinnedFirstDisabled(customEnabled))
      assertFalse(CollieChatFolderSql.isPinnedFirstDisabled(customNoCriteria))
      assertFalse(CollieChatFolderSql.isPinnedFirstDisabled(allChats))
      assertFalse(CollieChatFolderSql.isPinnedFirstDisabled(null))

      every { CollieFlags.criteriaRuleBuilder } returns false
      assertFalse(CollieChatFolderSql.isPinnedFirstDisabled(customDisabled))
    } finally {
      unmockkObject(CollieFlags)
    }
  }

  @Test
  fun `resolveChatTitle uses localized Note to Self label for self chat`() {
    assertEquals("Note to Self", CollieChatFolderSql.resolveChatTitle(rawTitle = "Alice", isSelf = true, noteToSelfTitle = "Note to Self"))
    assertEquals("Note to Self", CollieChatFolderSql.resolveChatTitle(rawTitle = null, isSelf = true, noteToSelfTitle = "Note to Self"))
    assertEquals("Alice", CollieChatFolderSql.resolveChatTitle(rawTitle = "Alice", isSelf = true, noteToSelfTitle = null))
    assertEquals("Book club", CollieChatFolderSql.resolveChatTitle(rawTitle = "Book club", isSelf = false, noteToSelfTitle = "Note to Self"))
  }

  @Test
  fun `AddToFolderBottomSheet ignores stale legacy flags for advanced-criteria folders`() {
    mockkObject(CollieFlags, CollieChatFolderRulesStore)
    try {
      every { CollieFlags.smartChatTabs } returns true
      every { CollieFlags.criteriaRuleBuilder } returns true

      val bookCriteria = CollieCriteriaSpec(
        domain = CriteriaDomain.CHAT,
        matchGroups = listOf(MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TITLE, CriteriaOperator.CONTAINS, CriteriaValue.Text("Book")))))
      )
      val folderId = ChatFolderId.generate()
      every { CollieChatFolderRulesStore.criteria(folderId) } returns bookCriteria

      // Parcelable strips criteria on the record, leaving stale showGroupChats = true.
      val parcelledConvertedFolder = ChatFolderRecord(
        id = 10L,
        name = "Books",
        chatFolderId = folderId,
        showGroupChats = true,
        showIndividualChats = false,
        includedChats = listOf(100L),
        excludedChats = listOf(200L),
        criteria = null
      )
      val parcelledIndividualFolder = parcelledConvertedFolder.copy(
        showGroupChats = false,
        showIndividualChats = true
      )

      assertTrue(hasAdvancedCriteria(parcelledConvertedFolder))
      // Non-included group/direct chats can still be explicitly added despite stale legacy flags.
      assertFalse(
        isThreadListAlreadyAdded(
          folder = parcelledConvertedFolder,
          threadIds = listOf(300L),
          threadTypes = listOf(AddToFolderBottomSheet.ThreadType.GROUP.value)
        )
      )
      assertFalse(
        isThreadListAlreadyAdded(
          folder = parcelledIndividualFolder,
          threadIds = listOf(301L),
          threadTypes = listOf(AddToFolderBottomSheet.ThreadType.INDIVIDUAL.value)
        )
      )
      // Explicitly included chat reports already added.
      assertTrue(
        isThreadListAlreadyAdded(
          folder = parcelledConvertedFolder,
          threadIds = listOf(100L),
          threadTypes = listOf(AddToFolderBottomSheet.ThreadType.GROUP.value)
        )
      )
      // Excluded chat is never already added.
      assertFalse(
        isThreadListAlreadyAdded(
          folder = parcelledConvertedFolder,
          threadIds = listOf(200L),
          threadTypes = listOf(AddToFolderBottomSheet.ThreadType.GROUP.value)
        )
      )

      // When criteriaRuleBuilder is off, legacy showGroupChats / showIndividualChats behavior applies.
      every { CollieFlags.criteriaRuleBuilder } returns false
      assertFalse(hasAdvancedCriteria(parcelledConvertedFolder))
      assertTrue(
        isThreadListAlreadyAdded(
          folder = parcelledConvertedFolder,
          threadIds = listOf(300L),
          threadTypes = listOf(AddToFolderBottomSheet.ThreadType.GROUP.value)
        )
      )
      assertTrue(
        isThreadListAlreadyAdded(
          folder = parcelledIndividualFolder,
          threadIds = listOf(301L),
          threadTypes = listOf(AddToFolderBottomSheet.ThreadType.INDIVIDUAL.value)
        )
      )
    } finally {
      unmockkObject(CollieFlags, CollieChatFolderRulesStore)
    }
  }

  @Test
  fun `rules store waits for persistence and leaves cache and observers unchanged on storage failure`() {
    var shouldFail = false
    val backing = mutableMapOf<String, String?>()
    val storage = object : KeyValuePersistentStorage {
      override fun writeDataSet(dataSet: KeyValueDataSet, removes: Collection<String>) {
        if (shouldFail) {
          throw IllegalStateException("disk full")
        }
        dataSet.values.forEach { (key, value) -> backing[key] = value as? String }
        removes.forEach { backing.remove(it) }
      }

      override fun getDataSet(): KeyValueDataSet {
        return KeyValueDataSet().apply {
          backing.forEach { (key, value) -> putString(key, value) }
        }
      }
    }
    val values = CollieChatFolderValues(KeyValueStore(storage, Executor { it.run() }))
    val observer = mockk<DatabaseObserver>(relaxed = true)

    mockkObject(SignalStore, AppDependencies)
    mockkStatic(SignalStore::class, AppDependencies::class)
    try {
      every { SignalStore.collieChatFolders } returns values
      every { AppDependencies.databaseObserver } returns observer

      val initial = CollieCatchAllConfig(mode = CollieCatchAllMode.UNCATEGORIZED, customName = "Later", hideWhenEmpty = false)
      CollieChatFolderRulesStore.setCatchAll(initial)
      assertEquals(initial, CollieChatFolderRulesStore.catchAll())
      verify(exactly = 1) { observer.notifyChatFolderObservers() }
      verify(exactly = 1) { observer.notifyConversationListListeners() }

      shouldFail = true
      val failedUpdate = CollieCatchAllConfig(mode = CollieCatchAllMode.UNCATEGORIZED, customName = "Broken", hideWhenEmpty = true)
      try {
        CollieChatFolderRulesStore.setCatchAll(failedUpdate)
        fail("Expected KeyValuePersistenceException on storage failure")
      } catch (_: KeyValuePersistenceException) {
        // Expected
      }

      assertEquals(initial, CollieChatFolderRulesStore.catchAll())
      verify(exactly = 1) { observer.notifyChatFolderObservers() }
      verify(exactly = 1) { observer.notifyConversationListListeners() }
    } finally {
      unmockkStatic(SignalStore::class, AppDependencies::class)
      unmockkObject(SignalStore, AppDependencies)
    }
  }

  @Test
  fun `orderBy ALPHABETICAL uses localized Note to Self title for self chat and escapes quotes`() {
    mockkObject(CollieFlags)
    try {
      every { CollieFlags.smartChatTabs } returns true
      every { CollieFlags.criteriaRuleBuilder } returns true

      val alphaAsc = CollieCriteriaSpec(
        domain = CriteriaDomain.CHAT,
        sort = SortSpec(SortKey.ALPHABETICAL.wire, SortDirection.ASC, pinnedFirst = true)
      )

      val withSelf = CollieChatFolderSql.orderBy(alphaAsc, selfRecipientId = 42L, noteToSelfTitle = "Note to Self")!!
      assertTrue(withSelf.contains("CASE WHEN ${ThreadTable.TABLE_NAME}.${ThreadTable.RECIPIENT_ID} = 42 THEN 'Note to Self' ELSE "))
      assertTrue(withSelf.contains("LOWER(CASE WHEN ${ThreadTable.TABLE_NAME}.${ThreadTable.RECIPIENT_ID} = 42 THEN 'Note to Self' ELSE "))

      val withApostrophe = CollieChatFolderSql.orderBy(alphaAsc, selfRecipientId = 42L, noteToSelfTitle = "User's Notes")!!
      assertTrue(withApostrophe.contains("THEN 'User''s Notes' ELSE "))

      val fallback = CollieChatFolderSql.orderBy(alphaAsc, selfRecipientId = null, noteToSelfTitle = "Note to Self")!!
      assertFalse(fallback.contains("THEN 'Note to Self'"))

      val blankTitleFallback = CollieChatFolderSql.orderBy(alphaAsc, selfRecipientId = 42L, noteToSelfTitle = "   ")!!
      assertFalse(blankTitleFallback.contains("= 42 THEN"))
    } finally {
      unmockkObject(CollieFlags)
    }
  }

  @Test
  fun `hasAnyCriteria honors flags and stored criteria`() {
    val folderId = ChatFolderId.generate()
    var storedJson: String? = null
    val values = mockk<CollieChatFolderValues>(relaxed = true)
    every { values.overlayJson } answers { storedJson }
    every { values.overlayJson = any() } answers { storedJson = firstArg() }

    mockkObject(CollieFlags, SignalStore, AppDependencies)
    mockkStatic(SignalStore::class, AppDependencies::class)
    try {
      every { CollieFlags.smartChatTabs } returns true
      every { CollieFlags.criteriaRuleBuilder } returns true
      every { SignalStore.collieChatFolders } returns values
      every { AppDependencies.databaseObserver } returns mockk(relaxed = true)

      assertFalse(CollieChatFolderRulesStore.hasAnyCriteria())

      CollieChatFolderRulesStore.setGroupSizeRule(folderId, CollieGroupSizeRule(maxMembers = 6))
      assertFalse(CollieChatFolderRulesStore.hasAnyCriteria())

      val spec = CollieCriteriaSpec(
        domain = CriteriaDomain.CHAT,
        matchGroups = listOf(MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TITLE, CriteriaOperator.CONTAINS, CriteriaValue.Text("Book")))))
      )
      CollieChatFolderRulesStore.setFolderRules(folderId, null, spec)
      assertTrue(CollieChatFolderRulesStore.hasAnyCriteria())

      every { CollieFlags.criteriaRuleBuilder } returns false
      assertFalse(CollieChatFolderRulesStore.hasAnyCriteria())

      every { CollieFlags.criteriaRuleBuilder } returns true
      every { CollieFlags.smartChatTabs } returns false
      assertFalse(CollieChatFolderRulesStore.hasAnyCriteria())
    } finally {
      unmockkStatic(SignalStore::class, AppDependencies::class)
      unmockkObject(CollieFlags, SignalStore, AppDependencies)
    }
  }
}
