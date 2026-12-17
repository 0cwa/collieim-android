/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.collie.criteria

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.thoughtcrime.securesms.collie.criteria.ui.MatchMode
import org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderEvent
import org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderReducer
import org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderState

class RuleBuilderStateTest {
  @Test
  fun `adding a group to an empty draft does not match every chat`() {
    val state = RuleBuilderReducer.reduce(RuleBuilderState(CollieCriteriaSpec(domain = CriteriaDomain.CHAT)), RuleBuilderEvent.AddGroup)
    assertEquals(1, state.spec.matchGroups.size)
    assertFalse(CollieCriteriaEngine.matches(state.spec, ChatCriteriaItem(id = "direct", type = ChatType.DIRECT)))
  }

  @Test
  fun `folder visibility applies to explicit includes`() {
    val config = SmartChatFolderConfig(includedChats = listOf("a"), showOnlyUnread = true, showMutedChats = false)
    val criteria = ChatFolderCriteriaAdapter.fromChatFolderConfig(config)
    assertEquals(config, ChatFolderCriteriaAdapter.toChatFolderConfig(criteria))
    assertFalse(ChatFolderCriteriaAdapter.evaluateChatFolderWithVisibility(criteria, ChatCriteriaItem(id = "a", type = ChatType.DIRECT)).visible)
    assertFalse(ChatFolderCriteriaAdapter.evaluateChatFolderWithVisibility(criteria, ChatCriteriaItem(id = "a", type = ChatType.DIRECT, isUnread = true, isMuted = true)).visible)
  }

  @Test
  fun `missing text does not satisfy a negative condition`() {
    val condition = CriteriaCondition(CriteriaField.CHAT_TITLE, CriteriaOperator.NOT_CONTAINS, CriteriaValue.Text("x"))
    val spec = CollieCriteriaSpec(CriteriaDomain.CHAT, matchGroups = listOf(MatchGroup("g", listOf(condition))))
    assertFalse(CollieCriteriaEngine.matches(spec, ChatCriteriaItem(id = "a", type = ChatType.DIRECT)))
  }

  @Test
  fun `builder adds conditions groups exceptions and inspector selection`() {
    var state = RuleBuilderState(CollieCriteriaSpec(CriteriaDomain.CHAT))
    state = RuleBuilderReducer.reduce(state, RuleBuilderEvent.AddCondition(0))
    state = RuleBuilderReducer.reduce(state, RuleBuilderEvent.AddGroup)
    state = RuleBuilderReducer.reduce(state, RuleBuilderEvent.AddException)
    state = RuleBuilderReducer.reduce(state, RuleBuilderEvent.Inspect("a"))
    assertEquals(listOf(1, 1), state.spec.matchGroups.map { it.conditions.size })
    assertEquals(1, state.spec.except.size)
    assertEquals(true, state.exceptionsExpanded)
    assertEquals("a", state.inspectedItemId)
  }

  @Test
  fun `row ids follow surviving groups and exceptions`() {
    val condition = CriteriaCondition(CriteriaField.CHAT_TITLE, CriteriaOperator.CONTAINS, CriteriaValue.Text("x"))
    val state = RuleBuilderState(CollieCriteriaSpec(CriteriaDomain.CHAT, matchGroups = listOf(MatchGroup("a", listOf(condition)), MatchGroup("b", listOf(condition))), except = listOf(condition, condition)))
    val groupId = state.groupRowIds[1][0]
    val exceptionId = state.exceptionRowIds[1]
    val afterGroup = RuleBuilderReducer.reduce(state, RuleBuilderEvent.RemoveGroup(0))
    val afterException = RuleBuilderReducer.reduce(afterGroup, RuleBuilderEvent.RemoveException(0))
    assertEquals(groupId, afterException.groupRowIds.single().single())
    assertEquals(exceptionId, afterException.exceptionRowIds.single())
    assertFalse(RuleBuilderState(afterException.spec).groupRowIds.single().single() == groupId)
  }

  @Test
  fun `unread sort ignores direction and puts unknown last within pinned sections`() {
    val chats = listOf(
      ChatCriteriaItem("unknown", ChatType.DIRECT, isUnread = null, lastActivityMs = 100),
      ChatCriteriaItem("read", ChatType.DIRECT, isUnread = false, lastActivityMs = 100),
      ChatCriteriaItem("b", ChatType.DIRECT, isUnread = true, lastActivityMs = 2),
      ChatCriteriaItem("a", ChatType.DIRECT, isUnread = true, lastActivityMs = 2),
      ChatCriteriaItem("old", ChatType.DIRECT, isUnread = true, lastActivityMs = 1),
      ChatCriteriaItem("pinned", ChatType.DIRECT, isUnread = false, isPinned = true)
    )
    for (direction in SortDirection.entries) {
      val sort = SortSpec(primary = SortKey.UNREAD_FIRST.wire, direction = direction, pinnedFirst = true)
      assertEquals(listOf("pinned", "a", "b", "old", "read", "unknown"), CriteriaSorter.sort(chats, sort, CriteriaDomain.CHAT).map { it.id })
    }
  }

  @Test
  fun `nearest sort round trips anchor and measures center distances`() {
    val sort = SortSpec(primary = SortKey.NEAREST_TO_AREA.wire, direction = SortDirection.ASC, anchor = GeoPoint(0.0, 0.0))
    val spec = CollieCriteriaSpec(CriteriaDomain.STORY, sort = sort)
    assertEquals(spec, CollieCriteriaJson.parse(CollieCriteriaJson.toJsonString(spec)))
    val stories = listOf(
      StoryCriteriaItem("missing"),
      StoryCriteriaItem("far", hasLocation = true, locationLat = 0.0, locationLng = 2.0),
      StoryCriteriaItem("near", hasLocation = true, locationLat = 0.0, locationLng = 1.0, locationRadiusMeters = 200000.0)
    )
    assertEquals(listOf("near", "far", "missing"), CriteriaSorter.sort(stories, sort, CriteriaDomain.STORY).map { it.id })
  }

  @Test
  fun `missing and invalid locations fail both geographic predicates`() {
    val area = CriteriaValue.Area(0.0, 0.0, 1000.0)
    val missing = StoryCriteriaItem("missing")
    val invalid = StoryCriteriaItem("invalid", hasLocation = true, locationLat = 91.0, locationLng = 0.0)
    for (op in listOf(CriteriaOperator.WITHIN_AREA, CriteriaOperator.OUTSIDE_AREA)) {
      val spec = CollieCriteriaSpec(CriteriaDomain.STORY, matchGroups = listOf(MatchGroup("g", listOf(CriteriaCondition(CriteriaField.STORY_GEO_AREA, op, area)))))
      assertFalse(CollieCriteriaEngine.matches(spec, missing))
      assertFalse(CollieCriteriaEngine.matches(spec, invalid))
    }
  }

  @Test
  fun `folder cycles fail closed even for negative membership`() {
    fun folder(id: String) = CollieCriteriaSpec(CriteriaDomain.CHAT, matchGroups = listOf(MatchGroup("g", listOf(CriteriaCondition(CriteriaField.CHAT_IN_FOLDER, CriteriaOperator.HAS_NONE, CriteriaValue.TextList(listOf(id)))))))
    val a = folder("b")
    val b = folder("a")
    val resolver = FolderResolver { id -> when (id) { "a" -> ResolvedFolder(a); "b" -> ResolvedFolder(b); else -> null } }
    assertFalse(CollieCriteriaEngine.matches(a, ChatCriteriaItem("x", ChatType.DIRECT), resolver, "a"))
  }

  @Test
  fun `tag scopes keep sender inherited and private tags distinct`() {
    val story = StoryCriteriaItem("s", tags = StoryTags(listOf("original"), listOf("sender"), listOf("inherited"), listOf("private")))
    fun matches(tag: String, scope: TagScope): Boolean {
      val condition = CriteriaCondition(CriteriaField.STORY_TAGS, CriteriaOperator.HAS_ANY, CriteriaValue.TextList(listOf(tag)), scope)
      return CollieCriteriaEngine.matches(CollieCriteriaSpec(CriteriaDomain.STORY, matchGroups = listOf(MatchGroup("g", listOf(condition)))), story)
    }
    assertFalse(matches("sender", TagScope.ORIGINAL_ONLY))
    assertEquals(true, matches("sender", TagScope.ORIGINAL_AND_SENDER))
    assertFalse(matches("inherited", TagScope.ORIGINAL_AND_SENDER))
    assertEquals(true, matches("inherited", TagScope.ALL_SHARED))
    assertFalse(matches("private", TagScope.ALL_SHARED))
    assertEquals(true, matches("private", TagScope.PRIVATE_ONLY))
  }

  @Test
  fun `match mode toggles between all and any while preserving row ids and auxiliary spec fields`() {
    val first = CriteriaCondition(CriteriaField.CHAT_TYPE, CriteriaOperator.IS, CriteriaValue.Text(ChatType.GROUP))
    val second = CriteriaCondition(CriteriaField.CHAT_IS_UNREAD, CriteriaOperator.IS_TRUE)
    val exception = CriteriaCondition(CriteriaField.CHAT_IS_MUTED, CriteriaOperator.IS_TRUE)
    val customSort = SortSpec(primary = SortKey.ALPHABETICAL.wire, direction = SortDirection.ASC, pinnedFirst = false)
    val initialSpec = CollieCriteriaSpec(
      domain = CriteriaDomain.CHAT,
      matchGroups = listOf(MatchGroup("group-2", listOf(first, second))),
      except = listOf(exception),
      alwaysIncludeIds = listOf("inc-1"),
      alwaysExcludeIds = listOf("exc-1"),
      sort = customSort
    )
    val initialState = RuleBuilderState(initialSpec)
    val originalRowIds = initialState.groupRowIds.single()
    assertEquals(MatchMode.ALL, initialState.matchMode)
    assertTrue(initialState.canChangeMatchMode)
    assertTrue(initialState.showMatchModeToggle)

    val anyState = RuleBuilderReducer.reduce(initialState, RuleBuilderEvent.SetMatchMode(MatchMode.ANY))
    assertEquals(MatchMode.ANY, anyState.matchMode)
    assertEquals(2, anyState.spec.matchGroups.size)
    assertEquals(listOf(listOf(first), listOf(second)), anyState.spec.matchGroups.map { it.conditions })
    assertEquals(2, anyState.spec.matchGroups.map { it.id }.toSet().size)
    assertEquals(listOf(listOf(originalRowIds[0]), listOf(originalRowIds[1])), anyState.groupRowIds)
    assertEquals(listOf(exception), anyState.spec.except)
    assertEquals(listOf("inc-1"), anyState.spec.alwaysIncludeIds)
    assertEquals(listOf("exc-1"), anyState.spec.alwaysExcludeIds)
    assertEquals(customSort, anyState.spec.sort)

    val backToAll = RuleBuilderReducer.reduce(anyState, RuleBuilderEvent.SetMatchMode(MatchMode.ALL))
    assertEquals(MatchMode.ALL, backToAll.matchMode)
    assertEquals(1, backToAll.spec.matchGroups.size)
    assertEquals(anyState.spec.matchGroups.first().id, backToAll.spec.matchGroups.single().id)
    assertEquals(listOf(first, second), backToAll.spec.matchGroups.single().conditions)
    assertEquals(listOf(originalRowIds), backToAll.groupRowIds)
    assertEquals(listOf(exception), backToAll.spec.except)
    assertEquals(listOf("inc-1"), backToAll.spec.alwaysIncludeIds)
    assertEquals(listOf("exc-1"), backToAll.spec.alwaysExcludeIds)
    assertEquals(customSort, backToAll.spec.sort)
  }

  @Test
  fun `match mode toggle visibility obeys condition count and flat group structure`() {
    val c1 = CriteriaCondition(CriteriaField.CHAT_TYPE, CriteriaOperator.IS, CriteriaValue.Text(ChatType.GROUP))
    val c2 = CriteriaCondition(CriteriaField.CHAT_IS_UNREAD, CriteriaOperator.IS_TRUE)
    val c3 = CriteriaCondition(CriteriaField.CHAT_IS_PINNED, CriteriaOperator.IS_TRUE)

    val emptyDraft = RuleBuilderState(CollieCriteriaSpec(CriteriaDomain.CHAT))
    assertTrue(emptyDraft.canChangeMatchMode)
    assertFalse(emptyDraft.showMatchModeToggle)
    assertEquals(MatchMode.ALL, emptyDraft.matchMode)

    val singleEmptyGroup = RuleBuilderState(CollieCriteriaSpec(CriteriaDomain.CHAT, matchGroups = listOf(MatchGroup("g1"))))
    assertTrue(singleEmptyGroup.canChangeMatchMode)
    assertFalse(singleEmptyGroup.showMatchModeToggle)

    val singleCondition = RuleBuilderState(CollieCriteriaSpec(CriteriaDomain.CHAT, matchGroups = listOf(MatchGroup("g1", listOf(c1)))))
    assertTrue(singleCondition.canChangeMatchMode)
    assertFalse(singleCondition.showMatchModeToggle)
    assertEquals(MatchMode.ALL, singleCondition.matchMode)

    val nestedGroups = RuleBuilderState(
      CollieCriteriaSpec(
        CriteriaDomain.CHAT,
        matchGroups = listOf(
          MatchGroup("g1", listOf(c1, c2)),
          MatchGroup("g2", listOf(c3))
        )
      )
    )
    assertFalse(nestedGroups.canChangeMatchMode)
    assertFalse(nestedGroups.showMatchModeToggle)
    assertEquals(MatchMode.ALL, nestedGroups.matchMode)

    val mixedWithEmptyGroup = RuleBuilderState(
      CollieCriteriaSpec(
        CriteriaDomain.CHAT,
        matchGroups = listOf(
          MatchGroup("g1", listOf(c1)),
          MatchGroup("g2", emptyList())
        )
      )
    )
    assertFalse(mixedWithEmptyGroup.canChangeMatchMode)
    assertFalse(mixedWithEmptyGroup.showMatchModeToggle)
  }

  @Test
  fun `set match mode on empty groups does not create a vacuous match group`() {
    val empty = RuleBuilderState(CollieCriteriaSpec(CriteriaDomain.CHAT))
    assertEquals(empty, RuleBuilderReducer.reduce(empty, RuleBuilderEvent.SetMatchMode(MatchMode.ALL)))
    assertEquals(empty, RuleBuilderReducer.reduce(empty, RuleBuilderEvent.SetMatchMode(MatchMode.ANY)))
  }

  @Test
  fun `set match mode is a no-op on nested groups mixed empty groups and already-selected mode`() {
    val c1 = CriteriaCondition(CriteriaField.CHAT_TYPE, CriteriaOperator.IS, CriteriaValue.Text(ChatType.GROUP))
    val c2 = CriteriaCondition(CriteriaField.CHAT_IS_UNREAD, CriteriaOperator.IS_TRUE)
    val c3 = CriteriaCondition(CriteriaField.CHAT_IS_PINNED, CriteriaOperator.IS_TRUE)

    val nested = RuleBuilderState(
      CollieCriteriaSpec(
        CriteriaDomain.CHAT,
        matchGroups = listOf(
          MatchGroup("g1", listOf(c1, c2)),
          MatchGroup("g2", listOf(c3))
        )
      )
    )
    assertEquals(nested, RuleBuilderReducer.reduce(nested, RuleBuilderEvent.SetMatchMode(MatchMode.ALL)))
    assertEquals(nested, RuleBuilderReducer.reduce(nested, RuleBuilderEvent.SetMatchMode(MatchMode.ANY)))

    val mixedWithEmpty = RuleBuilderState(
      CollieCriteriaSpec(
        CriteriaDomain.CHAT,
        matchGroups = listOf(
          MatchGroup("g1", listOf(c1)),
          MatchGroup("g2", emptyList())
        )
      )
    )
    assertEquals(mixedWithEmpty, RuleBuilderReducer.reduce(mixedWithEmpty, RuleBuilderEvent.SetMatchMode(MatchMode.ALL)))
    assertEquals(mixedWithEmpty, RuleBuilderReducer.reduce(mixedWithEmpty, RuleBuilderEvent.SetMatchMode(MatchMode.ANY)))

    val flatAll = RuleBuilderState(
      CollieCriteriaSpec(
        CriteriaDomain.CHAT,
        matchGroups = listOf(MatchGroup("custom-all", listOf(c1, c2)))
      )
    )
    assertEquals(flatAll, RuleBuilderReducer.reduce(flatAll, RuleBuilderEvent.SetMatchMode(MatchMode.ALL)))

    val flatAny = RuleBuilderState(
      CollieCriteriaSpec(
        CriteriaDomain.CHAT,
        matchGroups = listOf(
          MatchGroup("custom-any-1", listOf(c1)),
          MatchGroup("custom-any-2", listOf(c2))
        )
      )
    )
    assertEquals(flatAny, RuleBuilderReducer.reduce(flatAny, RuleBuilderEvent.SetMatchMode(MatchMode.ANY)))
  }
}
