/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.colors

import android.app.Application
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Color
import android.graphics.Rect
import android.util.TypedValue
import android.view.ContextThemeWrapper
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import im.molly.app.base.ApplicationInstance
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import io.reactivex.rxjava3.core.BackpressureStrategy
import io.reactivex.rxjava3.subjects.BehaviorSubject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import org.signal.core.ui.compose.theme.CustomThemeColor
import org.signal.core.util.crypto.AttachmentSecretProvider
import org.signal.storage.keyvalue.PlainTextKeyValueStore
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.conversation.colors.ui.ChatColorMappingModel
import org.thoughtcrime.securesms.conversation.colors.ui.ChatColorSelectionRepository
import org.thoughtcrime.securesms.conversation.colors.ui.ChatColorSelectionState
import org.thoughtcrime.securesms.conversation.v2.ConversationViewModel
import org.thoughtcrime.securesms.database.RecipientDatabaseTestUtils.createRecipient
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.keyvalue.ChatColorsValues
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.keyvalue.WallpaperValues
import org.thoughtcrime.securesms.util.DynamicTheme
import org.thoughtcrime.securesms.util.ThemePalettes
import org.thoughtcrime.securesms.wallpaper.ChatWallpaper
import org.thoughtcrime.securesms.wallpaper.GradientChatWallpaper
import org.thoughtcrime.securesms.wallpaper.SingleColorChatWallpaper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [35])
class AutoChatColorPaletteTest {

  private lateinit var app: Application

  @Before
  fun setUp() {
    app = ApplicationProvider.getApplicationContext()
    ApplicationInstance.setForTests(app)
    ShadowBuild.setManufacturer("Google")

    val prefs = app.getSharedPreferences("auto-chat-color-palette-test", Context.MODE_PRIVATE)
    prefs.edit().clear().commit()
    PlainTextKeyValueStore.init(prefs, 0)
    ThemePalettes.setStoredId(app, null)
    AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
    CustomThemeColor.clearThemeColorCache()
  }

  @After
  fun tearDown() {
    unmockkAll()
    CustomThemeColor.clearThemeColorCache()
    ThemePalettes.setStoredId(app, null)
    AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
    ApplicationInstance.clearForTests()
  }

  @Test
  fun `named palettes match Desktop PR 119 hexes and pass outgoing text contrast in light and dark modes`() {
    val expected = mapOf(
      ThemePalettes.COLLIE to (0xFF6F270F.toInt() to 0xFF6F270F.toInt()),
      "blue_tonal_spot" to (0xFF485D92.toInt() to 0xFF2F4578.toInt()),
      "teal_vibrant" to (0xFF006B5F.toInt() to 0xFF005048.toInt()),
      "plum_expressive" to (0xFF7B4D88.toInt() to 0xFF61356E.toInt()),
      "slate_neutral" to (0xFF55606A.toInt() to 0xFF3D4852.toInt())
    )

    for ((paletteId, pair) in expected) {
      val (expectedLight, expectedDark) = pair
      ThemePalettes.setStoredId(app, paletteId)

      AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
      val lightColor = ChatColorsPalette.Bubbles.autoDefault
      assertEquals(ChatColors.Id.Auto, lightColor.id)
      assertEquals("Light color mismatch for $paletteId", expectedLight, lightColor.asSingleColor())
      assertReadableInBothThemes(lightColor.asSingleColor(), "$paletteId light")

      AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
      val darkColor = ChatColorsPalette.Bubbles.autoDefault
      assertEquals(ChatColors.Id.Auto, darkColor.id)
      assertEquals("Dark color mismatch for $paletteId", expectedDark, darkColor.asSingleColor())
      assertReadableInBothThemes(darkColor.asSingleColor(), "$paletteId dark")
    }
  }

  @Test
  @Config(qualifiers = "notnight")
  fun `in-app dark override beats light system uiMode`() {
    ThemePalettes.setStoredId(app, "blue_tonal_spot")
    AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)

    assertEquals(0xFF2F4578.toInt(), ChatColorsPalette.Bubbles.autoDefault.asSingleColor())
  }

  @Test
  @Config(qualifiers = "night")
  fun `in-app light override beats dark system uiMode and Theme SYSTEM follows system uiMode`() {
    ThemePalettes.setStoredId(app, "teal_vibrant")

    AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
    assertEquals(0xFF006B5F.toInt(), ChatColorsPalette.Bubbles.autoDefault.asSingleColor())

    PlainTextKeyValueStore.theme = "system"
    AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
    assertEquals(0xFF005048.toInt(), ChatColorsPalette.Bubbles.autoDefault.asSingleColor())
  }

  @Test
  fun `uninitialized ApplicationInstance falls back to Collie Redwood`() {
    ApplicationInstance.clearForTests()
    assertEquals(ChatColors.forColor(ChatColors.Id.Auto, AutoChatColors.COLLIE_REDWOOD), ChatColorsPalette.Bubbles.autoDefault)
  }

  @Test
  fun `custom palette seeds resolve with contrast clamping for dark, saturated, and bright seeds`() {
    val darkSeed = 0xFF1B3A5C.toInt()
    val saturatedSeed = 0xFF336699.toInt()
    val brightSeeds = listOf(
      Color.WHITE,
      Color.YELLOW,
      0xFFFFEE58.toInt(),
      0xFF00FEE5.toInt(),
      Color.CYAN,
      Color.GREEN
    )

    for (darkMode in listOf(false, true)) {
      val resolvedDark = AutoChatColors.resolveColor(app, CustomThemeColor.selection(darkSeed), darkMode)
      assertReadableInBothThemes(resolvedDark, "custom dark seed (isDark=$darkMode)")

      val resolvedSaturated = AutoChatColors.resolveColor(app, CustomThemeColor.selection(saturatedSeed), darkMode)
      assertReadableInBothThemes(resolvedSaturated, "custom saturated seed (isDark=$darkMode)")

      for (brightSeed in brightSeeds) {
        val resolvedBright = AutoChatColors.resolveColor(app, CustomThemeColor.selection(brightSeed), darkMode)
        assertNotEquals("Bright seed ${brightSeed.toUInt().toString(16)} must be darkened", brightSeed, resolvedBright)
        assertReadableInBothThemes(resolvedBright, "custom bright seed ${brightSeed.toUInt().toString(16)} (isDark=$darkMode)")
      }
    }

    mockkObject(CollieFlags)
    every { CollieFlags.customAppearanceColor } returns true
    ThemePalettes.setStoredId(app, CustomThemeColor.selection(Color.YELLOW))
    AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
    val autoYellow = ChatColorsPalette.Bubbles.autoDefault.asSingleColor()
    assertNotEquals(Color.YELLOW, autoYellow)
    assertReadableInBothThemes(autoYellow, "end-to-end custom yellow")
  }

  @Test
  fun `custom palette uses CustomThemeColor resolved role when dynamic wrapping is available`() {
    val seed = 0xFF336699.toInt()
    val expectedLightPrimary = 0xFF285580.toInt()
    val expectedDarkContainer = 0xFF1D4064.toInt()

    mockkObject(CustomThemeColor)
    every {
      CustomThemeColor.resolveThemeColor(app, seed, false, com.google.android.material.R.attr.colorPrimary)
    } returns expectedLightPrimary
    every {
      CustomThemeColor.resolveThemeColor(app, seed, true, com.google.android.material.R.attr.colorPrimaryContainer)
    } returns expectedDarkContainer

    assertEquals(expectedLightPrimary, AutoChatColors.resolveColor(app, CustomThemeColor.selection(seed), isDark = false))
    assertEquals(expectedDarkContainer, AutoChatColors.resolveColor(app, CustomThemeColor.selection(seed), isDark = true))
  }

  @Test
  fun `clampForOutgoingTextContrast handles edge cases and enforces opaque 4_5 contrast`() {
    val transparentBlack = AutoChatColors.clampForOutgoingTextContrast(0x00000000)
    assertEquals(0xFF000000.toInt(), transparentBlack)
    assertEquals(0xFF, Color.alpha(transparentBlack))
    assertReadableInBothThemes(transparentBlack, "0x00000000")

    val opaqueBlack = AutoChatColors.clampForOutgoingTextContrast(0xFF000000.toInt())
    assertEquals(0xFF000000.toInt(), opaqueBlack)
    assertEquals(0xFF, Color.alpha(opaqueBlack))
    assertReadableInBothThemes(opaqueBlack, "0xFF000000")

    val opaqueWhite = AutoChatColors.clampForOutgoingTextContrast(0xFFFFFFFF.toInt())
    assertNotEquals(0xFFFFFFFF.toInt(), opaqueWhite)
    assertEquals(0xFF, Color.alpha(opaqueWhite))
    assertReadableInBothThemes(opaqueWhite, "0xFFFFFFFF")

    val semiTransparentDark = AutoChatColors.clampForOutgoingTextContrast(0x801A3B5C.toInt())
    assertEquals(0xFF1A3B5C.toInt(), semiTransparentDark)
    assertEquals(0xFF, Color.alpha(semiTransparentDark))
    assertReadableInBothThemes(semiTransparentDark, "semi-transparent dark")

    val semiTransparentBright = AutoChatColors.clampForOutgoingTextContrast(0x80FFFF88.toInt())
    assertEquals(0xFF, Color.alpha(semiTransparentBright))
    assertNotEquals(0xFFFFFF88.toInt(), semiTransparentBright)
    assertReadableInBothThemes(semiTransparentBright, "semi-transparent bright")

    for (brightInput in listOf(0xFFFFEE58.toInt(), 0xFF00FEE5.toInt(), 0x80FFFFFF.toInt())) {
      val clamped = AutoChatColors.clampForOutgoingTextContrast(brightInput)
      assertEquals(0xFF, Color.alpha(clamped))
      assertNotEquals(brightInput or (0xFF shl 24), clamped)
      assertReadableInBothThemes(clamped, "clamped ${brightInput.toUInt().toString(16)}")
    }
  }

  @Test
  fun `CustomThemeColor resolveThemeColor caches per seed dark attr contrast and rejects non-color typed values`() {
    val seed = 0xFF336699.toInt()
    val attr = com.google.android.material.R.attr.colorPrimary
    val lightThemedContext = ContextThemeWrapper(app, com.google.android.material.R.style.Theme_Material3_Light)
    val darkThemedContext = ContextThemeWrapper(app, com.google.android.material.R.style.Theme_Material3_Dark)

    var currentContrast = 0.0f
    var activeThemedContext: Context = lightThemedContext
    val uiModeManager = mockk<UiModeManager> {
      every { contrast } answers { currentContrast }
    }
    val mockContext = mockk<Context>(relaxed = true) {
      every { resources } returns app.resources
      every { getSystemService(UiModeManager::class.java) } returns uiModeManager
    }

    mockkStatic(DynamicColors::class)
    every { DynamicColors.wrapContextIfAvailable(any<Context>(), any<DynamicColorsOptions>()) } answers { activeThemedContext }

    // First call resolves and populates cache; second call with same key hits cache without re-wrapping.
    val firstColor = CustomThemeColor.resolveThemeColor(mockContext, seed, dark = false, attr = attr)
    assertTrue("Expected resolved Material colorPrimary", firstColor != null && Color.alpha(firstColor) == 0xFF)
    assertEquals(firstColor, CustomThemeColor.resolveThemeColor(mockContext, seed, dark = false, attr = attr))
    verify(exactly = 1) { DynamicColors.wrapContextIfAvailable(any<Context>(), any<DynamicColorsOptions>()) }

    // Changing system contrast misses cache and resolves the new contrast entry.
    currentContrast = 1.0f
    activeThemedContext = darkThemedContext
    val highContrastColor = CustomThemeColor.resolveThemeColor(mockContext, seed, dark = false, attr = attr)
    assertTrue("Expected distinct resolved color for new contrast", highContrastColor != null && highContrastColor != firstColor)
    verify(exactly = 2) { DynamicColors.wrapContextIfAvailable(any<Context>(), any<DynamicColorsOptions>()) }

    // Non-color TypedValue (e.g. boolean attribute with resourceId == 0) returns null and is NOT cached.
    val nonColorAttr = com.google.android.material.R.attr.isMaterialTheme
    val probe = TypedValue()
    assertTrue(darkThemedContext.theme.resolveAttribute(nonColorAttr, probe, true))
    assertEquals(0, probe.resourceId)
    assertNull(CustomThemeColor.resolveThemeColor(mockContext, seed, dark = false, attr = nonColorAttr))
    assertNull(CustomThemeColor.resolveThemeColor(mockContext, seed, dark = false, attr = nonColorAttr))
    verify(exactly = 4) { DynamicColors.wrapContextIfAvailable(any<Context>(), any<DynamicColorsOptions>()) }
  }

  @Test
  @Config(sdk = [31])
  fun `system palette on API 31 reads system_accent1_600 in light and system_accent1_700 in dark with clamping`() {
    val mockApp = mockk<Application>(relaxed = true)
    val brightLightAccent = 0xFFFFFF66.toInt()
    val readableDarkAccent = 0xFF2D4B6E.toInt()
    every { mockApp.getColor(android.R.color.system_accent1_600) } returns brightLightAccent
    every { mockApp.getColor(android.R.color.system_accent1_700) } returns readableDarkAccent

    val light = AutoChatColors.resolveColor(mockApp, ThemePalettes.SYSTEM, isDark = false)
    assertNotEquals("Bright API 31 light accent must be clamped", brightLightAccent, light)
    assertReadableInBothThemes(light, "system API 31 bright light")

    val dark = AutoChatColors.resolveColor(mockApp, ThemePalettes.SYSTEM, isDark = true)
    assertEquals(readableDarkAccent, dark)
    assertReadableInBothThemes(dark, "system API 31 dark")
  }

  @Test
  @Config(sdk = [34, 35])
  fun `system palette on API 34 and 35 reads system_primary_light and system_primary_container_dark with clamping`() {
    val mockApp = mockk<Application>(relaxed = true)
    val brightOemLight = 0xFFCCFFCC.toInt()
    val readableDarkContainer = 0xFF26476B.toInt()
    every { mockApp.getColor(android.R.color.system_primary_light) } returns brightOemLight
    every { mockApp.getColor(android.R.color.system_primary_container_dark) } returns readableDarkContainer

    val light = AutoChatColors.resolveColor(mockApp, ThemePalettes.SYSTEM, isDark = false)
    assertNotEquals("Bright OEM API 34+ light accent must be clamped", brightOemLight, light)
    assertReadableInBothThemes(light, "system API 34+ bright light")

    val dark = AutoChatColors.resolveColor(mockApp, ThemePalettes.SYSTEM, isDark = true)
    assertEquals(readableDarkContainer, dark)
    assertReadableInBothThemes(dark, "system API 34+ dark")

    for (brightSystemInput in listOf(0xFFFFFFFF.toInt(), 0xFFFFEE58.toInt(), 0xFF00FEE5.toInt(), 0x80FFFFFF.toInt())) {
      every { mockApp.getColor(android.R.color.system_primary_light) } returns brightSystemInput
      every { mockApp.getColor(android.R.color.system_primary_container_dark) } returns brightSystemInput

      for (darkMode in listOf(false, true)) {
        val clamped = AutoChatColors.resolveColor(mockApp, ThemePalettes.SYSTEM, isDark = darkMode)
        assertEquals(0xFF, Color.alpha(clamped))
        assertNotEquals(brightSystemInput or (0xFF shl 24), clamped)
        assertReadableInBothThemes(clamped, "system API 34+ bright ${brightSystemInput.toUInt().toString(16)} (isDark=$darkMode)")
      }
    }
  }

  @Test
  @Config(sdk = [34, 35])
  fun `system palette falls back to Collie Redwood on transparent color or missing resource`() {
    val transparentApp = mockk<Application>(relaxed = true)
    every { transparentApp.getColor(any()) } returns Color.TRANSPARENT
    assertEquals(AutoChatColors.COLLIE_REDWOOD, AutoChatColors.resolveColor(transparentApp, ThemePalettes.SYSTEM, isDark = false))
    assertEquals(AutoChatColors.COLLIE_REDWOOD, AutoChatColors.resolveColor(transparentApp, ThemePalettes.SYSTEM, isDark = true))

    val failingApp = mockk<Application>(relaxed = true)
    every { failingApp.getColor(any()) } throws Resources.NotFoundException("missing")
    assertEquals(AutoChatColors.COLLIE_REDWOOD, AutoChatColors.resolveColor(failingApp, ThemePalettes.SYSTEM, isDark = false))
    assertEquals(AutoChatColors.COLLIE_REDWOOD, AutoChatColors.resolveColor(failingApp, ThemePalettes.SYSTEM, isDark = true))
  }

  @Test
  @Config(sdk = [30])
  fun `system palette on API 30 falls back to Collie Redwood`() {
    assertEquals(AutoChatColors.COLLIE_REDWOOD, AutoChatColors.resolveColor(app, ThemePalettes.SYSTEM, isDark = false))
    assertEquals(AutoChatColors.COLLIE_REDWOOD, AutoChatColors.resolveColor(app, ThemePalettes.SYSTEM, isDark = true))
  }

  @Test
  @Config(sdk = [31, 34, 35])
  fun `system palette falls back to Collie Redwood when DynamicTheme reports dynamic colors unavailable`() {
    mockkStatic(DynamicTheme::class)
    every { DynamicTheme.isDynamicColorsAvailable() } returns false

    val mockApp = mockk<Application>(relaxed = true)
    every { mockApp.getColor(any()) } returns 0xFF2D4B6E.toInt()

    assertEquals(AutoChatColors.COLLIE_REDWOOD, AutoChatColors.resolveColor(mockApp, ThemePalettes.SYSTEM, isDark = false))
    assertEquals(AutoChatColors.COLLIE_REDWOOD, AutoChatColors.resolveColor(mockApp, ThemePalettes.SYSTEM, isDark = true))
    verify(exactly = 0) { mockApp.getColor(any()) }
  }

  @Test
  fun `wallpaper isolation keeps wallpaper autoChatColors untouched while no-wallpaper chats follow palette`() {
    mockSignalStoreForRecipients(globalWallpaper = null, globalChatColors = null)

    val derivedWallpaperColor = ChatColors.forColor(ChatColors.Id.Auto, 0xFF1F5E3B.toInt())
    val customWallpaper = mockk<ChatWallpaper> {
      every { autoChatColors } returns derivedWallpaperColor
    }

    val recipientWithNoWallpaper = createRecipient()
    val recipientWithBuiltInWallpaper = createRecipient(wallpaper = SingleColorChatWallpaper.NAVY)
    val recipientWithDerivedWallpaper = createRecipient(wallpaper = customWallpaper)

    ThemePalettes.setStoredId(app, "blue_tonal_spot")
    AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)

    assertEquals(0xFF485D92.toInt(), recipientWithNoWallpaper.chatColors.asSingleColor())
    assertEquals(ChatColorsPalette.Bubbles.BLUE.withId(ChatColors.Id.Auto), recipientWithBuiltInWallpaper.chatColors)
    assertEquals(derivedWallpaperColor, recipientWithDerivedWallpaper.chatColors)

    // Switching palettes updates the no-wallpaper recipient dynamically without replacing the Recipient instance.
    ThemePalettes.setStoredId(app, "plum_expressive")
    AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)

    assertEquals(0xFF61356E.toInt(), recipientWithNoWallpaper.chatColors.asSingleColor())
    assertEquals(ChatColorsPalette.Bubbles.BLUE.withId(ChatColors.Id.Auto), recipientWithBuiltInWallpaper.chatColors)
    assertEquals(derivedWallpaperColor, recipientWithDerivedWallpaper.chatColors)
  }

  @Test
  fun `ChatColorSelectionRepository Global and ChatColorSelectionState isolate wallpaper and follow active palette`() {
    val wallpaperValues = mockSignalStoreForRecipients(globalWallpaper = null, globalChatColors = null).first
    val repository = ChatColorSelectionRepository.create(app, null)

    ThemePalettes.setStoredId(app, "teal_vibrant")
    AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)

    val resolvedGlobal = awaitChatColors(repository)
    assertEquals(0xFF006B5F.toInt(), resolvedGlobal.asSingleColor())

    val stateWithoutWallpaper = ChatColorSelectionState(wallpaper = null, chatColors = resolvedGlobal)
    val autoModelWithoutWallpaper = stateWithoutWallpaper.chatColorModels.first() as ChatColorMappingModel
    assertEquals(0xFF006B5F.toInt(), autoModelWithoutWallpaper.chatColors.asSingleColor())

    // With a wallpaper set, both repository and selection state use wallpaper.autoChatColors.
    every { wallpaperValues.wallpaper } returns SingleColorChatWallpaper.NAVY
    val resolvedWithWallpaper = awaitChatColors(repository)
    assertEquals(ChatColorsPalette.Bubbles.BLUE.withId(ChatColors.Id.Auto), resolvedWithWallpaper)

    val stateWithWallpaper = ChatColorSelectionState(wallpaper = SingleColorChatWallpaper.NAVY, chatColors = resolvedWithWallpaper)
    val autoModelWithWallpaper = stateWithWallpaper.chatColorModels.first() as ChatColorMappingModel
    assertEquals(ChatColorsPalette.Bubbles.BLUE.withId(ChatColors.Id.Auto), autoModelWithWallpaper.chatColors)

    // Switching palette updates newly built state when no wallpaper is set.
    ThemePalettes.setStoredId(app, "slate_neutral")
    AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
    val updatedState = ChatColorSelectionState(wallpaper = null, chatColors = ChatColorsPalette.Bubbles.autoDefault)
    val updatedAutoModel = updatedState.chatColorModels.first() as ChatColorMappingModel
    assertEquals(0xFF3D4852.toInt(), updatedAutoModel.chatColors.asSingleColor())
  }

  @Test
  fun `ChatColorSelectionRepository Global ignores stale snapshotted Id Auto stored in SignalStore`() {
    val staleAuto = ChatColors.forColor(ChatColors.Id.Auto, 0xFF112233.toInt())
    val (wallpaperValues, chatColorsValues) = mockSignalStoreForRecipients(
      globalWallpaper = null,
      globalChatColors = staleAuto
    )
    val repository = ChatColorSelectionRepository.create(app, null)

    ThemePalettes.setStoredId(app, "teal_vibrant")
    AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)

    val resolvedWithoutWallpaper = awaitChatColors(repository)
    assertEquals(ChatColors.Id.Auto, resolvedWithoutWallpaper.id)
    assertEquals(0xFF006B5F.toInt(), resolvedWithoutWallpaper.asSingleColor())

    every { wallpaperValues.wallpaper } returns SingleColorChatWallpaper.NAVY
    val resolvedWithWallpaper = awaitChatColors(repository)
    assertEquals(ChatColorsPalette.Bubbles.BLUE.withId(ChatColors.Id.Auto), resolvedWithWallpaper)

    // Explicit non-Auto global color is still respected.
    val explicitGlobal = ChatColorsPalette.Bubbles.CRIMSON
    every { chatColorsValues.chatColors } returns explicitGlobal
    assertEquals(explicitGlobal, awaitChatColors(repository))
  }

  private fun awaitChatColors(repository: ChatColorSelectionRepository): ChatColors {
    val latch = CountDownLatch(1)
    val ref = AtomicReference<ChatColors>()
    repository.getChatColors {
      ref.set(it)
      latch.countDown()
    }
    assertTrue("Timed out waiting for ChatColorSelectionRepository.getChatColors", latch.await(5, TimeUnit.SECONDS))
    return requireNotNull(ref.get())
  }

  @Test
  fun `ConversationViewModel chat colors observable re-evaluates on refresh without a new recipient emission`() {
    mockSignalStoreForRecipients(globalWallpaper = null, globalChatColors = null)

    ThemePalettes.setStoredId(app, ThemePalettes.COLLIE)
    AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)

    val recipientSubject = BehaviorSubject.createDefault(createRecipient())
    val refreshSubject = BehaviorSubject.createDefault(Unit)
    val boundsSubject = BehaviorSubject.createDefault(Rect(0, 0, 1080, 1920))

    val emissions = mutableListOf<ChatColors>()
    val disposable = ConversationViewModel
      .buildChatColorsStateFlowable(
        ConversationViewModel
          .buildChatColorsDataObservable(recipientSubject, refreshSubject, boundsSubject)
          .toFlowable(BackpressureStrategy.LATEST)
      )
      .subscribe { emissions += it }

    try {
      assertEquals(1, emissions.size)
      assertEquals(AutoChatColors.COLLIE_REDWOOD, emissions.last().asSingleColor())

      // Refreshing without a palette change does not emit a duplicate value.
      refreshSubject.onNext(Unit)
      assertEquals(1, emissions.size)

      // Keyboard open/close (chatBounds-only changes) must not trigger redundant chatColorsState emissions.
      boundsSubject.onNext(Rect(0, 0, 1080, 1200))
      boundsSubject.onNext(Rect(0, 0, 1080, 1920))
      assertEquals(1, emissions.size)

      // Switching palette and firing refresh updates chatColors even though recipientSubject emitted nothing new.
      ThemePalettes.setStoredId(app, "blue_tonal_spot")
      refreshSubject.onNext(Unit)
      assertEquals(2, emissions.size)
      assertEquals(0xFF485D92.toInt(), emissions.last().asSingleColor())

      // Switching Light -> Dark and firing refresh updates again.
      AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
      refreshSubject.onNext(Unit)
      assertEquals(3, emissions.size)
      assertEquals(0xFF2F4578.toInt(), emissions.last().asSingleColor())
    } finally {
      disposable.dispose()
    }
  }

  @Test
  fun `ChatColorsMapper SUNSET resolves dynamic autoDefault instead of freezing at class load`() {
    ThemePalettes.setStoredId(app, ThemePalettes.COLLIE)
    AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
    assertEquals(AutoChatColors.COLLIE_REDWOOD, GradientChatWallpaper.SUNSET.autoChatColors.asSingleColor())

    ThemePalettes.setStoredId(app, "blue_tonal_spot")
    assertEquals(0xFF485D92.toInt(), GradientChatWallpaper.SUNSET.autoChatColors.asSingleColor())
  }

  private fun mockSignalStoreForRecipients(
    globalWallpaper: ChatWallpaper?,
    globalChatColors: ChatColors?
  ): Pair<WallpaperValues, ChatColorsValues> {
    mockkStatic(AppDependencies::class)
    every { AppDependencies.application } returns app

    mockkStatic(AttachmentSecretProvider::class)
    every { AttachmentSecretProvider.getInstance(any(), any()) } throws RuntimeException("Not needed in unit test")

    val wallpaperValues = mockk<WallpaperValues>()
    val chatColorsValues = mockk<ChatColorsValues>()
    every { wallpaperValues.wallpaper } returns globalWallpaper
    every { chatColorsValues.chatColors } returns globalChatColors
    every { chatColorsValues.hasChatColors } answers { chatColorsValues.chatColors != null }

    mockkObject(SignalStore)
    every { SignalStore.wallpaper } returns wallpaperValues
    every { SignalStore.chatColors } returns chatColorsValues

    return wallpaperValues to chatColorsValues
  }

  private fun assertReadableInBothThemes(background: Int, label: String) {
    val foregroundResources = listOf(
      "conversation_outgoing_body_color" to R.color.conversation_outgoing_body_color,
      "conversation_item_sent_text_primary_color" to R.color.conversation_item_sent_text_primary_color
    )

    for (mode in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
      val config = Configuration(app.resources.configuration).apply {
        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
      }
      val themedContext = app.createConfigurationContext(config)
      if (mode == Configuration.UI_MODE_NIGHT_YES) {
        assertEquals(
          "Expected dark conversation_outgoing_body_color to be #E0FFFFFF",
          0xE0FFFFFF.toInt(),
          ContextCompat.getColor(themedContext, R.color.conversation_outgoing_body_color)
        )
      }
      for ((fgName, fgRes) in foregroundResources) {
        val foreground = ContextCompat.getColor(themedContext, fgRes)
        val visible = ColorUtils.compositeColors(foreground, background)
        val contrast = ColorUtils.calculateContrast(visible, background)
        assertTrue(
          "$label must have >= 4.5:1 contrast against $fgName (mode=$mode fg=${foreground.toUInt().toString(16)} bg=${background.toUInt().toString(16)} contrast=$contrast)",
          contrast >= 4.5
        )
      }
    }
  }
}
