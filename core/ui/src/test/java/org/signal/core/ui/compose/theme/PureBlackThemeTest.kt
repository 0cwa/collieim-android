/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.core.ui.compose.theme

import android.app.Application
import android.view.ContextThemeWrapper
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.ui.R
import org.signal.core.ui.compose.Scaffolds
import org.signal.core.ui.compose.split.ListDetailNavDisplay
import org.signal.core.ui.compose.split.ListDetailSceneTestTags
import org.signal.core.ui.compose.split.PaneAnchor
import org.signal.core.ui.compose.split.TestDetailKey
import org.signal.core.ui.compose.split.TestListKey
import org.signal.core.ui.compose.split.detailEntry
import org.signal.core.ui.compose.split.listEntry
import org.signal.core.ui.compose.split.rememberListDetailPaneLayout
import org.signal.core.ui.compose.split.rememberListDetailPaneMetrics

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PureBlackThemeTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun `withPureBlack sets base surfaces to true black while keeping elevated containers and outlineVariant`() {
    for (palette in UserPalettes.all) {
      val dark = palette.dark
      val pureBlack = dark.withPureBlack()

      assertEquals(palette.id, Color.Black, pureBlack.background)
      assertEquals(palette.id, Color.Black, pureBlack.surface)
      assertEquals(palette.id, Color.Black, pureBlack.surfaceDim)
      assertEquals(palette.id, Color.Black, pureBlack.surfaceContainerLowest)

      assertEquals(palette.id, dark.surfaceContainerLow, pureBlack.surfaceContainerLow)
      assertEquals(palette.id, dark.surfaceContainer, pureBlack.surfaceContainer)
      assertEquals(palette.id, dark.surfaceContainerHigh, pureBlack.surfaceContainerHigh)
      assertEquals(palette.id, dark.surfaceContainerHighest, pureBlack.surfaceContainerHighest)
      assertEquals(palette.id, dark.surfaceVariant, pureBlack.surfaceVariant)
      assertEquals(palette.id, dark.outlineVariant, pureBlack.outlineVariant)

      assertNotEquals(palette.id, Color.Black, pureBlack.surfaceContainerLow)
      assertNotEquals(palette.id, Color.Black, pureBlack.surfaceContainer)
      assertNotEquals(palette.id, Color.Black, pureBlack.surfaceContainerHigh)
      assertNotEquals(palette.id, Color.Black, pureBlack.surfaceContainerHighest)
      assertTrue(palette.id, contrast(pureBlack.outlineVariant.toArgb(), Color.Black.toArgb()) >= 2.0)
    }
  }

  @Test
  fun `SignalTheme exposes isPureBlack only in dark mode on a Pure black host theme and preserves elevated surfaces`() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val pureBlackContext = ContextThemeWrapper(app, R.style.ThemeOverlay_Collie_PureBlack)

    var darkPureBlack = false
    var darkSurface: Color? = null
    var darkSurface1: Color? = null
    var darkSurface2: Color? = null
    var forcedLightInPureBlack = true
    var forcedLightSurface: Color? = null
    var forceLightColorsPureBlack = true
    var darkWithoutOverlay = true

    composeTestRule.setContent {
      CompositionLocalProvider(LocalContext provides pureBlackContext) {
        SignalTheme(isDarkMode = true, incognitoKeyboardEnabled = false) {
          darkPureBlack = SignalTheme.isPureBlack
          darkSurface = MaterialTheme.colorScheme.surface
          darkSurface1 = SignalTheme.colors.colorSurface1
          darkSurface2 = SignalTheme.colors.colorSurface2

          ForceLightColors {
            forceLightColorsPureBlack = SignalTheme.isPureBlack
          }
        }
        SignalTheme(isDarkMode = false, incognitoKeyboardEnabled = false) {
          forcedLightInPureBlack = SignalTheme.isPureBlack
          forcedLightSurface = MaterialTheme.colorScheme.surface
        }
      }
      CompositionLocalProvider(LocalContext provides app) {
        SignalTheme(isDarkMode = true, incognitoKeyboardEnabled = false) {
          darkWithoutOverlay = SignalTheme.isPureBlack
        }
      }
    }
    composeTestRule.waitForIdle()

    assertTrue(darkPureBlack)
    assertEquals(Color.Black, darkSurface)
    assertNotEquals(Color.Black, darkSurface1)
    assertNotEquals(Color.Black, darkSurface2)
    assertFalse(forcedLightInPureBlack)
    assertNotEquals(Color.Black, forcedLightSurface)
    assertFalse(forceLightColorsPureBlack)
    assertFalse(darkWithoutOverlay)
  }

  @OptIn(ExperimentalMaterial3Api::class)
  @Test
  fun `DefaultTopAppBar shows hairline divider in Pure Black only when scrolled`() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val pureBlackContext = ContextThemeWrapper(app, R.style.ThemeOverlay_Collie_PureBlack)
    lateinit var scrollState: androidx.compose.material3.TopAppBarState

    composeTestRule.setContent {
      CompositionLocalProvider(LocalContext provides pureBlackContext) {
        SignalTheme(isDarkMode = true, incognitoKeyboardEnabled = false) {
          val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
          scrollState = scrollBehavior.state
          Scaffolds.DefaultTopAppBar(
            title = "Settings",
            titleContent = { _, text -> Text(text) },
            onNavigationClick = {},
            navigationIcon = null,
            scrollBehavior = scrollBehavior
          )
        }
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag(Scaffolds.TEST_TAG_SCROLLED_PURE_BLACK_DIVIDER).assertDoesNotExist()

    composeTestRule.runOnIdle {
      scrollState.contentOffset = -120f
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag(Scaffolds.TEST_TAG_SCROLLED_PURE_BLACK_DIVIDER).assertIsDisplayed()
  }

  @OptIn(ExperimentalMaterial3Api::class)
  @Test
  fun `DefaultTopAppBar omits Pure Black divider outside Pure Black even when scrolled`() {
    lateinit var scrollState: androidx.compose.material3.TopAppBarState

    composeTestRule.setContent {
      SignalTheme(isDarkMode = true, incognitoKeyboardEnabled = false) {
        val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
        scrollState = scrollBehavior.state
        Scaffolds.DefaultTopAppBar(
          title = "Settings",
          titleContent = { _, text -> Text(text) },
          onNavigationClick = {},
          navigationIcon = null,
          scrollBehavior = scrollBehavior
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.runOnIdle {
      scrollState.contentOffset = -120f
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag(Scaffolds.TEST_TAG_SCROLLED_PURE_BLACK_DIVIDER).assertDoesNotExist()
  }

  @OptIn(ExperimentalMaterial3Api::class)
  @Test
  fun `CollapsingTopAppBar shows hairline divider in Pure Black when overlapped`() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val pureBlackContext = ContextThemeWrapper(app, R.style.ThemeOverlay_Collie_PureBlack)
    lateinit var scrollState: androidx.compose.material3.TopAppBarState

    composeTestRule.setContent {
      CompositionLocalProvider(LocalContext provides pureBlackContext) {
        SignalTheme(isDarkMode = true, incognitoKeyboardEnabled = false) {
          val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
          scrollState = scrollBehavior.state
          Scaffolds.CollapsingTopAppBar(
            title = "Settings",
            onNavigationClick = {},
            navigationIcon = null,
            scrollBehavior = scrollBehavior
          )
        }
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag(Scaffolds.TEST_TAG_SCROLLED_PURE_BLACK_DIVIDER).assertDoesNotExist()

    composeTestRule.runOnIdle {
      scrollState.heightOffsetLimit = -200f
      scrollState.heightOffset = -200f
      scrollState.contentOffset = -300f
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag(Scaffolds.TEST_TAG_SCROLLED_PURE_BLACK_DIVIDER).assertIsDisplayed()
  }

  @Test
  @Config(qualifiers = "w800dp-h700dp")
  fun `ListDetailNavDisplay shows hairline split divider only in Pure Black SPLIT anchor`() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val pureBlackContext = ContextThemeWrapper(app, R.style.ThemeOverlay_Collie_PureBlack)
    val usePureBlack = mutableStateOf(true)
    val paneAnchor = mutableStateOf(PaneAnchor.SPLIT)

    composeTestRule.setContent {
      CompositionLocalProvider(LocalContext provides if (usePureBlack.value) pureBlackContext else app) {
        SignalTheme(isDarkMode = true, incognitoKeyboardEnabled = false) {
          val backStack = remember { mutableStateListOf<NavKey>(TestListKey.ROOT, TestDetailKey(1)) }
          val entries = rememberDecoratedNavEntries(
            backStack = backStack,
            entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator()),
            entryProvider = entryProvider {
              listEntry<TestListKey> { Text("List") }
              detailEntry<TestDetailKey> { Text("Detail") }
            }
          )
          BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            ListDetailNavDisplay(
              entries = entries,
              isSplitPane = true,
              paneAnchor = paneAnchor.value,
              onBack = {},
              onExitDetail = {},
              layout = rememberListDetailPaneLayout(
                paneAnchor = paneAnchor.value,
                maxWidth = maxWidth,
                onAnchorSelected = {},
                collapsedListWidth = 80.dp,
                metrics = rememberListDetailPaneMetrics(partitionWidthProvider = { 13.dp })
              )
            )
          }
        }
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag(ListDetailSceneTestTags.PURE_BLACK_DIVIDER).assertIsDisplayed()

    composeTestRule.runOnIdle {
      paneAnchor.value = PaneAnchor.DETAIL_ONLY
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(ListDetailSceneTestTags.PURE_BLACK_DIVIDER).assertDoesNotExist()

    composeTestRule.runOnIdle {
      paneAnchor.value = PaneAnchor.LIST_ONLY
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(ListDetailSceneTestTags.PURE_BLACK_DIVIDER).assertDoesNotExist()

    composeTestRule.runOnIdle {
      paneAnchor.value = PaneAnchor.SPLIT
      usePureBlack.value = false
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag(ListDetailSceneTestTags.PURE_BLACK_DIVIDER).assertDoesNotExist()
  }

  private fun contrast(a: Int, b: Int): Double {
    val la = ColorUtils.calculateLuminance(a)
    val lb = ColorUtils.calculateLuminance(b)
    return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
  }
}
