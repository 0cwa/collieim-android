/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.collie.criteria

import android.app.Application
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.ui.CoreUiDependenciesRule
import org.signal.core.ui.compose.theme.SignalTheme
import org.thoughtcrime.securesms.collie.criteria.ui.CollieRuleBuilder
import org.thoughtcrime.securesms.collie.criteria.ui.CollieRuleBuilderTestTags
import org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderEvent
import org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderReducer
import org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderState
import org.thoughtcrime.securesms.flags.CollieFlags

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CollieRuleBuilderTest {
  @get:Rule val compose = createComposeRule()
  @get:Rule val dependencies = CoreUiDependenciesRule(ApplicationProvider.getApplicationContext())

  @Before
  fun setUp() {
    mockkObject(CollieFlags)
    every { CollieFlags.criteriaRuleBuilder } returns true
  }

  @After
  fun tearDown() {
    unmockkObject(CollieFlags)
  }

  @Test
  fun `editing groups and exceptions and inspecting a match`() {
    compose.setContent {
      var state by androidx.compose.runtime.remember { mutableStateOf(RuleBuilderState(CollieCriteriaSpec(CriteriaDomain.CHAT))) }
      SignalTheme {
        CollieRuleBuilder(state, { state = RuleBuilderReducer.reduce(state, it) }, listOf(ChatCriteriaItem("group", ChatType.GROUP)), { it.id }, Modifier.verticalScroll(rememberScrollState()))
      }
    }
    compose.onNodeWithTag(CollieRuleBuilderTestTags.addCondition(0)).performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.condition(0, 0)).assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.itemAvatar("group"), useUnmergedTree = true).assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.itemBadge("group"), useUnmergedTree = true).assertTextEquals("Match")
    compose.onNodeWithTag(CollieRuleBuilderTestTags.ADD_GROUP).performScrollTo().performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.OR_PILL).assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.ADD_EXCEPTION).performScrollTo().performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.EXCEPT_CARD).assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_COUNT).assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.itemBadge("group"), useUnmergedTree = true).assertTextEquals("Skipped")
    compose.onNodeWithTag(CollieRuleBuilderTestTags.item("group")).performScrollTo().performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.WHY_INSPECTOR).assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.clause(0, 0)).assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.exceptionClause(0)).assertExists()
  }

  @Test
  fun `removing a condition updates the remaining editor text`() {
    val first = CriteriaCondition(CriteriaField.CHAT_TITLE, CriteriaOperator.CONTAINS, CriteriaValue.Text("first"))
    val second = CriteriaCondition(CriteriaField.CHAT_TITLE, CriteriaOperator.CONTAINS, CriteriaValue.Text("second"))
    val state = mutableStateOf(RuleBuilderState(CollieCriteriaSpec(CriteriaDomain.CHAT, matchGroups = listOf(MatchGroup("g", listOf(first, second))))))
    compose.setContent {
      SignalTheme { CollieRuleBuilder(state.value, { state.value = RuleBuilderReducer.reduce(state.value, it) }, emptyList(), { it.id }, Modifier.verticalScroll(rememberScrollState())) }
    }
    compose.onNodeWithText("first").assertExists()
    compose.onNodeWithText("second").assertExists()
    compose.runOnIdle { state.value = RuleBuilderReducer.reduce(state.value, org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderEvent.RemoveCondition(0, 0)) }
    compose.onNodeWithText("first").assertDoesNotExist()
    compose.onNodeWithText("second").assertExists()
  }

  @Test
  fun `removing a row does not transfer partial numeric input`() {
    val condition = CriteriaCondition(CriteriaField.CHAT_GROUP_MEMBER_COUNT, CriteriaOperator.GTE, CriteriaValue.None)
    val state = mutableStateOf(RuleBuilderState(CollieCriteriaSpec(CriteriaDomain.CHAT, matchGroups = listOf(MatchGroup("g", listOf(condition, condition))))))
    compose.setContent {
      SignalTheme { CollieRuleBuilder(state.value, { state.value = RuleBuilderReducer.reduce(state.value, it) }, emptyList(), { it.id }, Modifier.verticalScroll(rememberScrollState())) }
    }
    compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(CollieRuleBuilderTestTags.condition(0, 0)))).performTextInput("-")
    compose.runOnIdle { state.value = RuleBuilderReducer.reduce(state.value, org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderEvent.RemoveCondition(0, 0)) }
    compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(CollieRuleBuilderTestTags.condition(0, 0)))).performTextInput("3")
    compose.runOnIdle { org.junit.Assert.assertEquals(CriteriaValue.Number(3.0), state.value.spec.matchGroups.single().conditions.single().value) }
  }

  @Test
  fun `adding a row preserves unfinished input in existing row`() {
    val condition = CriteriaCondition(CriteriaField.CHAT_GROUP_MEMBER_COUNT, CriteriaOperator.GTE, CriteriaValue.None)
    val state = mutableStateOf(RuleBuilderState(CollieCriteriaSpec(CriteriaDomain.CHAT, matchGroups = listOf(MatchGroup("g", listOf(condition))))))
    compose.setContent {
      SignalTheme { CollieRuleBuilder(state.value, { state.value = RuleBuilderReducer.reduce(state.value, it) }, emptyList(), { it.id }, Modifier.verticalScroll(rememberScrollState())) }
    }
    val input = hasSetTextAction() and hasAnyAncestor(hasTestTag(CollieRuleBuilderTestTags.condition(0, 0)))
    compose.onNode(input).performTextInput("-")
    compose.runOnIdle { state.value = RuleBuilderReducer.reduce(state.value, org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderEvent.AddCondition(0)) }
    compose.onNodeWithText("-").assertExists()
    compose.onNode(input).performTextInput("3")
    compose.runOnIdle { org.junit.Assert.assertEquals(CriteriaValue.Number(-3.0), state.value.spec.matchGroups.single().conditions.first().value) }
  }

  @Test
  fun `rule builder does not render when TrailBlazer Beta gate is off`() {
    every { CollieFlags.criteriaRuleBuilder } returns false
    val state = RuleBuilderState(CollieCriteriaSpec(CriteriaDomain.CHAT))
    compose.setContent {
      SignalTheme { CollieRuleBuilder(state, {}, emptyList(), { it.id }) }
    }
    org.junit.Assert.assertTrue(compose.onAllNodes(hasTestTag(CollieRuleBuilderTestTags.SUMMARY)).fetchSemanticsNodes().isEmpty())
  }

  @Test
  fun `match mode toggle appears only for multi-condition flat specs and switches between all and any`() {
    val state = mutableStateOf(RuleBuilderState(CollieCriteriaSpec(CriteriaDomain.CHAT)))
    compose.setContent {
      SignalTheme {
        CollieRuleBuilder(
          state = state.value,
          onEvent = { state.value = RuleBuilderReducer.reduce(state.value, it) },
          items = emptyList(),
          itemLabel = { it.id },
          modifier = Modifier.verticalScroll(rememberScrollState())
        )
      }
    }

    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_MODE_TOGGLE).assertDoesNotExist()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.addCondition(0)).performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_MODE_TOGGLE).assertDoesNotExist()

    compose.onNodeWithTag(CollieRuleBuilderTestTags.addCondition(0)).performScrollTo().performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_MODE_TOGGLE).assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_MODE_ALL).assertIsSelected()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_MODE_ANY).assertIsNotSelected()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.OR_PILL).assertDoesNotExist()

    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_MODE_ANY).performScrollTo().performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_MODE_ANY).assertIsSelected()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.OR_PILL).assertExists()
    assertEquals(2, state.value.spec.matchGroups.size)

    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_MODE_ALL).performScrollTo().performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_MODE_ALL).assertIsSelected()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.OR_PILL).assertDoesNotExist()
    assertEquals(1, state.value.spec.matchGroups.size)

    compose.onNodeWithTag(CollieRuleBuilderTestTags.ADD_GROUP).performScrollTo().performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_MODE_TOGGLE).assertDoesNotExist()
  }

  @Test
  fun `preview sorts matched first within spec sort and displays Match and Skipped badges`() {
    val items = listOf(
      ChatCriteriaItem(id = "direct-b", type = ChatType.DIRECT, title = "Beta"),
      ChatCriteriaItem(id = "group-z", type = ChatType.GROUP, title = "Zeta"),
      ChatCriteriaItem(id = "direct-g", type = ChatType.DIRECT, title = "Gamma"),
      ChatCriteriaItem(id = "group-a", type = ChatType.GROUP, title = "Alpha")
    )
    val state = mutableStateOf(
      RuleBuilderState(
        CollieCriteriaSpec(
          domain = CriteriaDomain.CHAT,
          matchGroups = listOf(MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TYPE, CriteriaOperator.IS, CriteriaValue.Text(ChatType.GROUP))))),
          sort = SortSpec(primary = SortKey.ALPHABETICAL.wire, direction = SortDirection.ASC, pinnedFirst = false)
        )
      )
    )
    compose.setContent {
      SignalTheme {
        CollieRuleBuilder(
          state = state.value,
          onEvent = { state.value = RuleBuilderReducer.reduce(state.value, it) },
          items = items,
          itemLabel = { (it as ChatCriteriaItem).title ?: it.id },
          modifier = Modifier.verticalScroll(rememberScrollState())
        )
      }
    }

    compose.onNodeWithTag(CollieRuleBuilderTestTags.itemBadge("group-a"), useUnmergedTree = true).assertTextEquals("Match")
    compose.onNodeWithTag(CollieRuleBuilderTestTags.itemBadge("group-z"), useUnmergedTree = true).assertTextEquals("Match")
    compose.onNodeWithTag(CollieRuleBuilderTestTags.itemBadge("direct-b"), useUnmergedTree = true).assertTextEquals("Skipped")
    compose.onNodeWithTag(CollieRuleBuilderTestTags.itemBadge("direct-g"), useUnmergedTree = true).assertTextEquals("Skipped")

    fun topOf(id: String): Float = compose.onNodeWithTag(CollieRuleBuilderTestTags.item(id)).fetchSemanticsNode().positionInRoot.y
    assertTrue(topOf("group-a") < topOf("group-z"))
    assertTrue(topOf("group-z") < topOf("direct-b"))
    assertTrue(topOf("direct-b") < topOf("direct-g"))

    compose.runOnIdle {
      state.value = RuleBuilderReducer.reduce(
        state.value,
        RuleBuilderEvent.SetSort(SortSpec(primary = SortKey.ALPHABETICAL.wire, direction = SortDirection.DESC, pinnedFirst = false))
      )
    }
    assertTrue(topOf("group-z") < topOf("group-a"))
    assertTrue(topOf("group-a") < topOf("direct-g"))
    assertTrue(topOf("direct-g") < topOf("direct-b"))
  }

  @Test
  fun `preview caps rows at six with show all and show fewer toggle and opens WhyInspector`() {
    val items = listOf(
      ChatCriteriaItem(id = "g1", type = ChatType.GROUP, title = "Group 1", lastActivityMs = 800),
      ChatCriteriaItem(id = "g2", type = ChatType.GROUP, title = "Group 2", lastActivityMs = 700),
      ChatCriteriaItem(id = "g3", type = ChatType.GROUP, title = "Group 3", lastActivityMs = 600),
      ChatCriteriaItem(id = "d1", type = ChatType.DIRECT, title = "Direct 1", lastActivityMs = 500),
      ChatCriteriaItem(id = "d2", type = ChatType.DIRECT, title = "Direct 2", lastActivityMs = 400),
      ChatCriteriaItem(id = "d3", type = ChatType.DIRECT, title = "Direct 3", lastActivityMs = 300),
      ChatCriteriaItem(id = "d4", type = ChatType.DIRECT, title = "Direct 4", lastActivityMs = 200),
      ChatCriteriaItem(id = "d5", type = ChatType.DIRECT, title = "Direct 5", lastActivityMs = 100)
    )
    val state = mutableStateOf(
      RuleBuilderState(
        CollieCriteriaSpec(
          domain = CriteriaDomain.CHAT,
          matchGroups = listOf(MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TYPE, CriteriaOperator.IS, CriteriaValue.Text(ChatType.GROUP)))))
        )
      )
    )
    compose.setContent {
      SignalTheme {
        CollieRuleBuilder(
          state = state.value,
          onEvent = { state.value = RuleBuilderReducer.reduce(state.value, it) },
          items = items,
          itemLabel = { (it as ChatCriteriaItem).title ?: it.id },
          modifier = Modifier.verticalScroll(rememberScrollState()),
          itemAvatar = { item -> Text("AV:${item.id}") }
        )
      }
    }

    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_COUNT).assertTextEquals("Matches 3 of 8 chats")
    listOf("g1", "g2", "g3", "d1", "d2", "d3").forEach { id ->
      compose.onNodeWithTag(CollieRuleBuilderTestTags.item(id)).assertExists()
    }
    compose.onNodeWithTag(CollieRuleBuilderTestTags.item("d4")).assertDoesNotExist()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.item("d5")).assertDoesNotExist()
    compose.onNode(
      hasTestTag(CollieRuleBuilderTestTags.itemAvatar("g1")) and hasAnyDescendant(hasText("AV:g1")),
      useUnmergedTree = true
    ).assertExists()

    compose.onNodeWithTag(CollieRuleBuilderTestTags.PREVIEW_SHOW_ALL).performScrollTo()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.PREVIEW_SHOW_ALL).assertTextEquals("Show all (8)")
    compose.onNodeWithTag(CollieRuleBuilderTestTags.PREVIEW_SHOW_ALL).performClick()

    compose.onNodeWithTag(CollieRuleBuilderTestTags.item("d4")).assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.item("d5")).assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.PREVIEW_SHOW_ALL).performScrollTo().assertTextEquals("Show fewer")

    compose.onNodeWithTag(CollieRuleBuilderTestTags.item("d5")).performScrollTo().performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.WHY_INSPECTOR).assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.clause(0, 0)).assertExists()

    compose.onNodeWithTag(CollieRuleBuilderTestTags.PREVIEW_SHOW_ALL).performScrollTo().performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.item("d5")).assertDoesNotExist()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.PREVIEW_SHOW_ALL).assertTextEquals("Show all (8)")
  }

  @Test
  fun `sort selector hides direction for default and unread first`() {
    val state = mutableStateOf(RuleBuilderState(CollieCriteriaSpec(CriteriaDomain.CHAT, sort = SortSpec(primary = SortKey.DEFAULT.wire))))
    compose.setContent {
      SignalTheme {
        CollieRuleBuilder(
          state = state.value,
          onEvent = { state.value = RuleBuilderReducer.reduce(state.value, it) },
          items = emptyList(),
          itemLabel = { it.id },
          modifier = Modifier.verticalScroll(rememberScrollState())
        )
      }
    }

    compose.onNodeWithTag(CollieRuleBuilderTestTags.SORT_KEY).assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.SORT_DIRECTION).assertDoesNotExist()

    compose.runOnIdle {
      state.value = RuleBuilderReducer.reduce(state.value, RuleBuilderEvent.SetSort(SortSpec(primary = SortKey.UNREAD_FIRST.wire)))
    }
    compose.onNodeWithTag(CollieRuleBuilderTestTags.SORT_DIRECTION).assertDoesNotExist()

    for (key in listOf(SortKey.ALPHABETICAL, SortKey.LAST_ACTIVITY, SortKey.GROUP_SIZE)) {
      compose.runOnIdle {
        state.value = RuleBuilderReducer.reduce(state.value, RuleBuilderEvent.SetSort(SortSpec(primary = key.wire, direction = key.naturalDirection)))
      }
      compose.onNodeWithTag(CollieRuleBuilderTestTags.SORT_DIRECTION).assertExists()
    }
  }
}
