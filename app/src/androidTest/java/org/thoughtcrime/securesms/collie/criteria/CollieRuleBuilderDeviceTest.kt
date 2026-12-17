/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.collie.criteria

import androidx.activity.ComponentActivity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.core.ui.compose.theme.SignalTheme
import org.thoughtcrime.securesms.collie.criteria.ui.CollieRuleBuilder
import org.thoughtcrime.securesms.collie.criteria.ui.CollieRuleBuilderTestTags
import org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderEvent
import org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderReducer
import org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderState
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.testing.SignalActivityRule

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 35, maxSdkVersion = 35)
class CollieRuleBuilderDeviceTest {
  @get:Rule val harness = SignalActivityRule(othersCount = 0, networkEnabled = false)
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test fun builderExplainsARealEvaluation() {
    assumeTrue("Requires TrailBlazer Beta criteriaRuleBuilder", CollieFlags.criteriaRuleBuilder)
    val previewItems = listOf(
      ChatCriteriaItem("direct-1", ChatType.DIRECT, title = "Alice", lastActivityMs = 800),
      ChatCriteriaItem("direct-2", ChatType.DIRECT, title = "Bob", lastActivityMs = 700),
      ChatCriteriaItem("direct-3", ChatType.DIRECT, title = "Charlie", lastActivityMs = 600),
      ChatCriteriaItem("direct-4", ChatType.DIRECT, title = "Dana", lastActivityMs = 500),
      ChatCriteriaItem("direct-5", ChatType.DIRECT, title = "Eli", lastActivityMs = 400),
      ChatCriteriaItem("group-1", ChatType.GROUP, title = "Design", lastActivityMs = 300),
      ChatCriteriaItem("group-2", ChatType.GROUP, title = "Hiking", lastActivityMs = 200),
      ChatCriteriaItem("group-3", ChatType.GROUP, title = "Family", lastActivityMs = 100)
    )
    compose.setContent {
      var state by remember { mutableStateOf(RuleBuilderState(CollieCriteriaSpec(CriteriaDomain.CHAT))) }
      SignalTheme {
        CollieRuleBuilder(
          state = state,
          onEvent = { state = RuleBuilderReducer.reduce(state, it) },
          items = previewItems,
          itemLabel = { (it as ChatCriteriaItem).title ?: it.id },
          modifier = Modifier.verticalScroll(rememberScrollState())
        )
      }
    }
    holdForCapture("initial")

    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_MODE_TOGGLE).assertDoesNotExist()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.PREVIEW_SHOW_ALL).performScrollTo().assertTextEquals("Show all (8)")
    compose.onNodeWithTag(CollieRuleBuilderTestTags.item("group-2")).assertDoesNotExist()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.item("group-3")).assertDoesNotExist()

    compose.onNodeWithTag(CollieRuleBuilderTestTags.addCondition(0)).performScrollTo().performClick()

    fun topOf(id: String): Float = compose.onNodeWithTag(CollieRuleBuilderTestTags.item(id)).fetchSemanticsNode().positionInRoot.y
    assertTrue(topOf("group-1") < topOf("group-2"))
    assertTrue(topOf("group-2") < topOf("group-3"))
    assertTrue(topOf("group-3") < topOf("direct-1"))
    compose.onNodeWithTag(CollieRuleBuilderTestTags.item("direct-4")).assertDoesNotExist()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.item("direct-5")).assertDoesNotExist()

    compose.onNodeWithTag(CollieRuleBuilderTestTags.PREVIEW_SHOW_ALL).performScrollTo().performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.item("direct-4")).assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.item("direct-5")).assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.PREVIEW_SHOW_ALL).performScrollTo().assertTextEquals("Show fewer").performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.item("direct-5")).assertDoesNotExist()

    compose.onNodeWithTag(CollieRuleBuilderTestTags.addCondition(0)).performScrollTo().performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_MODE_TOGGLE).performScrollTo().assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_MODE_ALL).assertIsSelected()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_MODE_ANY).assertIsNotSelected().performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_MODE_ANY).assertIsSelected()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.OR_PILL).assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_MODE_ALL).performScrollTo().performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_MODE_ALL).assertIsSelected()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.OR_PILL).assertDoesNotExist()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.PREVIEW_SHOW_ALL).performScrollTo()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.MATCH_MODE_TOGGLE).performScrollTo()
    holdForCapture("matched-mode")

    compose.onNodeWithTag(CollieRuleBuilderTestTags.SORT_DIRECTION).assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.SORT_KEY).performScrollTo().performClick()
    compose.onNodeWithText("Unread first").performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.SORT_DIRECTION).assertDoesNotExist()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.SORT_KEY).performScrollTo().performClick()
    compose.onNodeWithText("Recent activity").performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.SORT_DIRECTION).assertExists()

    compose.onNodeWithTag(CollieRuleBuilderTestTags.ADD_EXCEPTION).performScrollTo().performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.item("group-1")).performScrollTo().performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.WHY_INSPECTOR).assertExists().performScrollTo()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.exceptionClause(0)).assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.clause(0, 0)).assertExists()
    holdForCapture("inspector")
  }

  @Test fun sortDirectionHiddenForDefaultAndUnreadFirst() {
    assumeTrue("Requires TrailBlazer Beta criteriaRuleBuilder", CollieFlags.criteriaRuleBuilder)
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
    compose.onNodeWithTag(CollieRuleBuilderTestTags.SORT_DIRECTION).assertDoesNotExist()
    compose.runOnIdle {
      state.value = RuleBuilderReducer.reduce(state.value, RuleBuilderEvent.SetSort(SortSpec(primary = SortKey.UNREAD_FIRST.wire)))
    }
    compose.onNodeWithTag(CollieRuleBuilderTestTags.SORT_DIRECTION).assertDoesNotExist()
    compose.runOnIdle {
      state.value = RuleBuilderReducer.reduce(state.value, RuleBuilderEvent.SetSort(SortSpec(primary = SortKey.ALPHABETICAL.wire, direction = SortDirection.ASC)))
    }
    compose.onNodeWithTag(CollieRuleBuilderTestTags.SORT_DIRECTION).assertExists()
  }

  private fun holdForCapture(state: String) {
    if (InstrumentationRegistry.getArguments().getString("capture") == "true") {
      android.util.Log.i("CollieCriteriaCapture", state)
      Thread.sleep(30000)
    }
  }
}
