/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.collie.criteria

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Test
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
}
