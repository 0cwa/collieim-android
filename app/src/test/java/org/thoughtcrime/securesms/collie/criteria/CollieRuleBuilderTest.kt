/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.collie.criteria

import android.app.Application
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.junit.After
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
    compose.onNodeWithTag(CollieRuleBuilderTestTags.ADD_GROUP).performScrollTo().performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.OR_PILL).assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.ADD_EXCEPTION).performScrollTo().performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.EXCEPT_CARD).assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_COUNT).assertExists()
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
}
