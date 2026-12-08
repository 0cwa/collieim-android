/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.main

import android.app.Application
import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.signal.core.ui.compose.theme.SignalTheme
import org.signal.core.ui.util.ThemeUtil
import org.signal.core.util.logging.Log
import org.signal.storage.keyvalue.PlainTextKeyValueStore
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.conversation.v2.ConversationToolbarOnScrollHelper
import org.thoughtcrime.securesms.testutil.EmptyLogger
import org.thoughtcrime.securesms.util.DynamicNoActionBarTheme
import org.thoughtcrime.securesms.util.Material3OnScrollHelper
import org.thoughtcrime.securesms.util.ThemePalettes
import org.thoughtcrime.securesms.wallpaper.SingleColorChatWallpaper
import com.google.android.material.R as MaterialR

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PureBlackChromeTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private lateinit var context: Application
  private val activities = mutableListOf<ActivityController<ThemedFragmentActivity>>()

  @Before
  fun setUp() {
    Log.initialize(EmptyLogger())
    context = ApplicationProvider.getApplicationContext()
    val preferences = context.getSharedPreferences("pure-black-chrome-test", Context.MODE_PRIVATE)
    preferences.edit().clear().commit()
    PlainTextKeyValueStore.init(preferences, 0)
    ThemePalettes.setStoredId(context, null)
    ThemePalettes.setPureBlack(context, false)
  }

  @After
  fun tearDown() {
    activities.asReversed().forEach { it.pause().stop().destroy() }
  }

  @Test
  @Config(qualifiers = "night")
  fun `MainNavigationBar renders true black container and top divider in Pure Black`() {
    ThemePalettes.setPureBlack(context, true)
    val pureBlackActivity = createActivity()
    ThemePalettes.setPureBlack(context, false)
    val regularDarkActivity = createActivity()

    var pureBlackNavColor: Color? = null
    var regularDarkNavColor: Color? = null

    composeTestRule.setContent {
      CompositionLocalProvider(LocalContext provides pureBlackActivity) {
        SignalTheme(isDarkMode = true, incognitoKeyboardEnabled = false) {
          pureBlackNavColor = mainNavigationBarContainerColor()
          MainNavigationBar(
            state = MainNavigationBarState(currentListLocation = MainListRoute.Chats),
            onDestinationSelected = {}
          )
        }
      }
      CompositionLocalProvider(LocalContext provides regularDarkActivity) {
        SignalTheme(isDarkMode = true, incognitoKeyboardEnabled = false) {
          regularDarkNavColor = mainNavigationBarContainerColor()
        }
      }
    }
    composeTestRule.waitForIdle()

    assertEquals(Color.Black, pureBlackNavColor)
    assertNotEquals(Color.Black, regularDarkNavColor)
    composeTestRule.onNodeWithTag(MainNavigationBarTestTags.PURE_BLACK_BAR_DIVIDER).assertIsDisplayed()
  }

  @Test
  @Config(qualifiers = "night")
  fun `MainNavigationBar omits Pure Black divider outside Pure Black`() {
    ThemePalettes.setPureBlack(context, false)
    val regularDarkActivity = createActivity()

    composeTestRule.setContent {
      CompositionLocalProvider(LocalContext provides regularDarkActivity) {
        SignalTheme(isDarkMode = true, incognitoKeyboardEnabled = false) {
          MainNavigationBar(
            state = MainNavigationBarState(currentListLocation = MainListRoute.Chats),
            onDestinationSelected = {}
          )
        }
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag(MainNavigationBarTestTags.PURE_BLACK_BAR_DIVIDER).assertDoesNotExist()
  }

  @Test
  @Config(qualifiers = "night")
  fun `MainNavigationRail renders end hairline divider in Pure Black`() {
    ThemePalettes.setPureBlack(context, true)
    val pureBlackActivity = createActivity()

    composeTestRule.setContent {
      CompositionLocalProvider(LocalContext provides pureBlackActivity) {
        SignalTheme(isDarkMode = true, incognitoKeyboardEnabled = false) {
          MainNavigationRail(
            state = MainNavigationBarState(currentListLocation = MainListRoute.Chats),
            mainFloatingActionButtonsCallback = MainFloatingActionButtonsCallback.Empty,
            onDestinationSelected = {}
          )
        }
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag(MainNavigationBarTestTags.PURE_BLACK_RAIL_DIVIDER).assertIsDisplayed()
  }

  @Test
  @Config(qualifiers = "night")
  fun `MainToolbar shows scrolled divider only when scrolled in Pure Black and hides it in SEARCH mode`() {
    ThemePalettes.setPureBlack(context, true)
    val pureBlackActivity = createActivity()
    val scrolledState = androidx.compose.runtime.mutableStateOf(false)

    composeTestRule.setContent {
      CompositionLocalProvider(LocalContext provides pureBlackActivity) {
        SignalTheme(isDarkMode = true, incognitoKeyboardEnabled = false) {
          MainToolbar(
            state = MainToolbarState(
              mode = MainToolbarMode.BASIC,
              isScrolled = scrolledState.value
            ),
            callback = MainToolbarCallback.Empty
          )
        }
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag(MainToolbarTestTags.PURE_BLACK_SCROLLED_DIVIDER).assertDoesNotExist()

    composeTestRule.runOnIdle {
      scrolledState.value = true
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag(MainToolbarTestTags.PURE_BLACK_SCROLLED_DIVIDER).assertIsDisplayed()

    assertEquals(
      false,
      shouldShowPureBlackScrolledDivider(
        isPureBlack = true,
        state = MainToolbarState(mode = MainToolbarMode.SEARCH, isScrolled = true)
      )
    )
    assertEquals(
      true,
      shouldShowPureBlackScrolledDivider(
        isPureBlack = true,
        state = MainToolbarState(mode = MainToolbarMode.FULL, isScrolled = true)
      )
    )
  }

  @Test
  @Config(qualifiers = "night")
  fun `Material3OnScrollHelper setColorImmediate reapplies scrolled state on tab resume`() {
    ThemePalettes.setPureBlack(context, true)
    val activity = createActivity()
    val scrolledEvents = mutableListOf<Boolean>()
    val helper = Material3OnScrollHelper(
      activity = activity,
      onScrolledStateChanged = { scrolledEvents += it },
      lifecycleOwner = activity
    )

    val scrollView = androidx.core.widget.NestedScrollView(activity)
    helper.attach(scrollView)
    assertEquals(listOf(false), scrolledEvents)

    scrolledEvents.clear()
    helper.setColorImmediate()
    assertEquals(listOf(false), scrolledEvents)
  }

  @Test
  @Config(qualifiers = "night")
  fun `Material3OnScrollHelper keeps scrolled toolbar true black in Pure Black while preserving chat folder chip contrast`() {
    for (palette in listOf(ThemePalettes.COLLIE, "teal_vibrant", "blue_tonal_spot")) {
      ThemePalettes.setSelection(context, palette)
      ThemePalettes.setPureBlack(context, true)
      val pureBlackActivity = createActivity()
      val pureBlackHelper = Material3OnScrollHelper(activity = pureBlackActivity, lifecycleOwner = pureBlackActivity)

      assertEquals(palette, AndroidColor.BLACK, pureBlackHelper.inactiveColorSet.toolbarColor)
      assertEquals(palette, AndroidColor.BLACK, pureBlackHelper.activeColorSet.toolbarColor)
      assertEquals(
        palette,
        ThemeUtil.getThemedColor(pureBlackActivity, MaterialR.attr.colorSurfaceContainer),
        pureBlackHelper.activeColorSet.chatFolderColor
      )
      assertNotEquals(palette, AndroidColor.BLACK, pureBlackHelper.activeColorSet.chatFolderColor)

      ThemePalettes.setPureBlack(context, false)
      val regularDarkActivity = createActivity()
      val regularHelper = Material3OnScrollHelper(activity = regularDarkActivity, lifecycleOwner = regularDarkActivity)

      assertEquals(
        palette,
        ThemeUtil.getThemedColor(regularDarkActivity, MaterialR.attr.colorSurfaceContainer),
        regularHelper.activeColorSet.toolbarColor
      )
      assertNotEquals(palette, AndroidColor.BLACK, regularHelper.activeColorSet.toolbarColor)
    }
  }

  @Test
  @Config(qualifiers = "night")
  fun `ConversationToolbarOnScrollHelper uses true black scrolled toolbar in Pure Black without wallpaper`() {
    ThemePalettes.setPureBlack(context, true)
    val activity = createActivity()

    val noWallpaperHelper = ConversationToolbarOnScrollHelper(
      activity = activity,
      toolbarBackgrounds = emptyList(),
      onSetToolbarColor = {},
      wallpaperProvider = { null },
      releaseNotesProvider = { false },
      lifecycleOwner = activity
    )
    assertEquals(AndroidColor.BLACK, noWallpaperHelper.inactiveColorSet.toolbarColor)
    assertEquals(AndroidColor.BLACK, noWallpaperHelper.activeColorSet.toolbarColor)

    val withWallpaperHelper = ConversationToolbarOnScrollHelper(
      activity = activity,
      toolbarBackgrounds = emptyList(),
      onSetToolbarColor = {},
      wallpaperProvider = { SingleColorChatWallpaper.NAVY },
      releaseNotesProvider = { false },
      lifecycleOwner = activity
    )
    assertEquals(
      ThemeUtil.getThemedColor(activity, R.color.conversation_toolbar_color_wallpaper_scrolled),
      withWallpaperHelper.activeColorSet.toolbarColor
    )
  }

  private fun createActivity(): ThemedFragmentActivity {
    return Robolectric.buildActivity(ThemedFragmentActivity::class.java)
      .setup()
      .also { activities += it }
      .get()
  }

  class ThemedFragmentActivity : FragmentActivity() {
    private val dynamicTheme = DynamicNoActionBarTheme()

    override fun onCreate(savedInstanceState: Bundle?) {
      dynamicTheme.onCreate(this)
      super.onCreate(savedInstanceState)
    }
  }
}
