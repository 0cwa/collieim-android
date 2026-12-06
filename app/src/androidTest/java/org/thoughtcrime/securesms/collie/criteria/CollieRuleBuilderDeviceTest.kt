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
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.core.ui.compose.theme.SignalTheme
import org.thoughtcrime.securesms.collie.criteria.ui.CollieRuleBuilder
import org.thoughtcrime.securesms.collie.criteria.ui.CollieRuleBuilderTestTags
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
    compose.setContent {
      var state by remember { mutableStateOf(RuleBuilderState(CollieCriteriaSpec(CriteriaDomain.CHAT))) }
      SignalTheme {
        CollieRuleBuilder(state, { state = RuleBuilderReducer.reduce(state, it) }, listOf(ChatCriteriaItem("group", ChatType.GROUP)), { it.id }, Modifier.verticalScroll(rememberScrollState()))
      }
    }
    holdForCapture("initial")
    compose.onNodeWithTag(CollieRuleBuilderTestTags.addCondition(0)).performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.ADD_EXCEPTION).performScrollTo().performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.item("group")).performScrollTo().performClick()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.WHY_INSPECTOR).assertExists().performScrollTo()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.exceptionClause(0)).assertExists()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.clause(0, 0)).assertExists()
    holdForCapture("inspector")
  }

  private fun holdForCapture(state: String) {
    if (InstrumentationRegistry.getArguments().getString("capture") == "true") {
      android.util.Log.i("CollieCriteriaCapture", state)
      Thread.sleep(30000)
    }
  }
}
