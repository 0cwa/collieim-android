package org.thoughtcrime.securesms.conversation.colors

import android.app.Application
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Color
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import im.molly.app.base.ApplicationInstance
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.database.model.databaseprotos.ChatColor
import org.thoughtcrime.securesms.wallpaper.GradientChatWallpaper
import org.thoughtcrime.securesms.wallpaper.SingleColorChatWallpaper
import org.thoughtcrime.securesms.wallpaper.UriChatWallpaper

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class CollieChatColorsTest {
  @Before
  fun setApplication() {
    ApplicationInstance.setForTests(ApplicationProvider.getApplicationContext())
  }

  @After
  fun clearApplication() {
    ApplicationInstance.clearForTests()
  }

  @Test
  fun `automatic photo without a derived color and sunset wallpapers use Collie Redwood`() {
    val photo = UriChatWallpaper(Uri.parse("content://wallpaper/example"), 0f)
    assertEquals(ChatColorsPalette.Bubbles.autoDefault, photo.autoChatColors)
    assertEquals(ChatColorsPalette.Bubbles.autoDefault, GradientChatWallpaper.SUNSET.autoChatColors)
  }

  @Test
  fun `automatic navy wallpaper uses blue`() {
    assertEquals(ChatColorsPalette.Bubbles.BLUE.withId(ChatColors.Id.Auto), SingleColorChatWallpaper.NAVY.autoChatColors)
  }

  @Test
  fun `explicit saved purple choices survive deserialization`() {
    for (color in listOf(ChatColorsPalette.Bubbles.ULTRAMARINE, ChatColorsPalette.Bubbles.EMBER)) {
      assertEquals(color, ChatColors.forChatColor(color.id, color.serialize()))
    }
  }

  @Test
  @Config(sdk = [31, 35])
  fun `system chat color keeps its identity and resolves the Android accent independently of app theme`() {
    val system = ChatColors.system()
    val app = ApplicationProvider.getApplicationContext<Application>()
    val systemColor = app.getColor(android.R.color.system_accent1_700)

    assertEquals(ChatColors.Id.System, ChatColors.Id.forLongValue(-3L))
    assertEquals(ChatColors.Id.System, ChatColors.forChatColor(ChatColors.Id.System, system.serialize()).id)
    assertEquals(SystemChatColor.clampForOutgoingContrast(systemColor), system.asSingleColor())
    assertTrue(systemColor != 0)
  }

  @Test
  @Config(sdk = [35])
  fun `legacy serialized System chat color canonicalizes equality hashCode and resolved colors`() {
    val liveAccent = 0xFF2F4578.toInt()
    val app = mockk<Application>()
    every { app.getColor(android.R.color.system_accent1_700) } returns liveAccent
    ApplicationInstance.setForTests(app)

    val legacyUltramarineProto = ChatColor.Builder()
      .singleColor(ChatColor.SingleColor.Builder().color(0xFF6448E5.toInt()).build())
      .build()
    val deserializedLegacy = ChatColors.forChatColor(ChatColors.Id.System, legacyUltramarineProto)
    val deserializedEmpty = ChatColors.forChatColor(ChatColors.Id.System, ChatColor.Builder().build())
    val directLegacy = ChatColors.forColor(ChatColors.Id.System, 0xFF6448E5.toInt())
    val canonical = ChatColors.system()

    for (candidate in listOf(deserializedLegacy, deserializedEmpty, directLegacy)) {
      assertEquals(canonical, candidate)
      assertEquals(canonical.hashCode(), candidate.hashCode())
      assertEquals(SystemChatColor.getColor(), candidate.asSingleColor())
      assertArrayEquals(intArrayOf(SystemChatColor.getColor()), candidate.getColors())
    }
    assertEquals(ChatColorsPalette.Bubbles.autoDefault.asSingleColor(), deserializedLegacy.singleColor)
    assertEquals(ChatColorsPalette.Bubbles.autoDefault.asSingleColor(), deserializedEmpty.singleColor)
  }

  @Test
  @Config(sdk = [35])
  fun `system chat color reads the current application accent on each render`() {
    val app = mockk<Application>()
    val firstAccent = 0xff2f4578.toInt()
    val secondAccent = 0xff62374b.toInt()
    every { app.getColor(android.R.color.system_accent1_700) } returnsMany listOf(firstAccent, secondAccent)
    ApplicationInstance.setForTests(app)

    val system = ChatColors.system()
    assertEquals(firstAccent, system.asSingleColor())
    assertEquals(secondAccent, system.asSingleColor())
  }

  @Test
  @Config(sdk = [31, 35])
  fun `system chat color keeps message body and link text readable in light and dark themes`() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val background = ChatColors.system().asSingleColor()

    for (mode in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
      val config = Configuration(app.resources.configuration).apply {
        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
      }
      val themedContext = app.createConfigurationContext(config)
      // Outgoing body and link text use conversation_outgoing_body_color and
      // conversation_item_sent_text_primary_color. Secondary text is used for
      // captions and metadata and has intentionally lower contrast in the app palette.
      for (colorId in listOf(
        R.color.conversation_outgoing_body_color,
        R.color.conversation_item_sent_text_primary_color
      )) {
        val foreground = ContextCompat.getColor(themedContext, colorId)
        val visible = ColorUtils.compositeColors(foreground, background)
        val contrast = ColorUtils.calculateContrast(visible, background)
        assertTrue(
          "System message text and links must have at least 4.5:1 contrast in light and dark themes: mode=$mode colorId=$colorId foreground=${foreground.toUInt().toString(16)} background=${background.toUInt().toString(16)} contrast=$contrast",
          contrast >= 4.5
        )
      }
    }
  }

  @Test
  @Config(sdk = [30])
  fun `system chat color falls back to autoDefault on unsupported Android`() {
    val resolved = ChatColors.system().asSingleColor()
    assertEquals(ChatColorsPalette.Bubbles.autoDefault.asSingleColor(), resolved)
    assertNotEquals(ChatColorsPalette.Bubbles.default.asSingleColor(), resolved)
  }

  @Test
  fun `system chat color constructor stores autoDefault as its fallback single color`() {
    val system = ChatColors.system()
    assertEquals(ChatColorsPalette.Bubbles.autoDefault.asSingleColor(), system.singleColor)
    assertNotEquals(ChatColorsPalette.Bubbles.default.asSingleColor(), system.singleColor)
  }

  @Test
  @Config(sdk = [35])
  fun `system chat color falls back to autoDefault when OS accent is transparent or unavailable`() {
    val expectedFallback = ChatColorsPalette.Bubbles.autoDefault.asSingleColor()
    val app = mockk<Application>()

    every { app.getColor(android.R.color.system_accent1_700) } returns 0x00000000
    ApplicationInstance.setForTests(app)
    assertEquals(expectedFallback, ChatColors.system().asSingleColor())

    every { app.getColor(android.R.color.system_accent1_700) } returns 0x00123456
    assertEquals(expectedFallback, ChatColors.system().asSingleColor())

    every { app.getColor(android.R.color.system_accent1_700) } throws Resources.NotFoundException("missing accent")
    assertEquals(expectedFallback, ChatColors.system().asSingleColor())

    ApplicationInstance.clearForTests()
    assertEquals(expectedFallback, ChatColors.system().asSingleColor())
  }

  @Test
  @Config(sdk = [35])
  fun `system chat color keeps readable dark OEM accent unchanged and forces opaque alpha`() {
    val darkAccent = 0xFF215A47.toInt()
    val pureBlack = 0xFF000000.toInt()
    assertTrue(SystemChatColor.hasOutgoingTextContrast(darkAccent))
    assertEquals(darkAccent, SystemChatColor.clampForOutgoingContrast(darkAccent))
    assertEquals(darkAccent, SystemChatColor.clampForOutgoingContrast(0x80215A47.toInt()))
    assertTrue(SystemChatColor.hasOutgoingTextContrast(pureBlack))
    assertEquals(pureBlack, SystemChatColor.clampForOutgoingContrast(pureBlack))

    val app = mockk<Application>()
    every { app.getColor(android.R.color.system_accent1_700) } returns darkAccent
    ApplicationInstance.setForTests(app)
    assertEquals(darkAccent, ChatColors.system().asSingleColor())

    every { app.getColor(android.R.color.system_accent1_700) } returns pureBlack
    assertEquals(pureBlack, ChatColors.system().asSingleColor())
  }

  @Test
  @Config(sdk = [35])
  fun `system chat color clamps overly bright OEM accents proportionally to readable contrast`() {
    val baseApp = ApplicationProvider.getApplicationContext<Application>()
    val brightAccents = listOf(
      0xFFFFFFFF.toInt(),
      0xFFFFEE58.toInt(),
      0xFF90CAF9.toInt(),
      0xFF00FEE5.toInt(),
      0xFFFFB74D.toInt()
    )

    for (rawAccent in brightAccents) {
      assertFalse(
        "Raw accent ${rawAccent.toUInt().toString(16)} should fail contrast before clamping",
        SystemChatColor.hasOutgoingTextContrast(rawAccent)
      )

      val mockApp = mockk<Application>()
      every { mockApp.getColor(android.R.color.system_accent1_700) } returns rawAccent
      ApplicationInstance.setForTests(mockApp)

      val clamped = ChatColors.system().asSingleColor()
      assertEquals(0xFF, Color.alpha(clamped))
      assertNotEquals(rawAccent, clamped)
      assertTrue(
        "Clamped accent ${clamped.toUInt().toString(16)} must satisfy hasOutgoingTextContrast",
        SystemChatColor.hasOutgoingTextContrast(clamped)
      )

      // Verify proportional channel darkening (largest channel ratio bounds the others within rounding).
      val rawR = Color.red(rawAccent)
      val rawG = Color.green(rawAccent)
      val rawB = Color.blue(rawAccent)
      val clampedR = Color.red(clamped)
      val clampedG = Color.green(clamped)
      val clampedB = Color.blue(clamped)
      assertTrue(clampedR <= rawR && clampedG <= rawG && clampedB <= rawB)
      val nonZeroRatios = listOf(
        rawR to clampedR,
        rawG to clampedG,
        rawB to clampedB
      ).filter { (raw, _) -> raw > 0 }.map { (raw, cl) -> cl.toDouble() / raw.toDouble() }
      assertTrue(nonZeroRatios.max() - nonZeroRatios.min() <= 0.02)

      // Verify >= 4.5:1 contrast against Android's outgoing body and primary text colors in light and dark modes.
      for (mode in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
        val config = Configuration(baseApp.resources.configuration).apply {
          uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
        }
        val themedContext = baseApp.createConfigurationContext(config)
        for (colorId in listOf(
          R.color.conversation_outgoing_body_color,
          R.color.conversation_item_sent_text_primary_color
        )) {
          val foreground = ContextCompat.getColor(themedContext, colorId)
          val visible = ColorUtils.compositeColors(foreground, clamped)
          val contrast = ColorUtils.calculateContrast(visible, clamped)
          assertTrue(
            "Clamped accent ${clamped.toUInt().toString(16)} (from ${rawAccent.toUInt().toString(16)}) must have >= 4.5:1 contrast in mode=$mode colorId=$colorId, got $contrast",
            contrast >= 4.5
          )
        }
      }
    }

    // Semi-transparent bright accent is clamped to >= 4.5:1 contrast and forced opaque.
    val mockSemiTransparentApp = mockk<Application>()
    every { mockSemiTransparentApp.getColor(android.R.color.system_accent1_700) } returns 0x80FFFFFF.toInt()
    ApplicationInstance.setForTests(mockSemiTransparentApp)
    val clampedSemiTransparent = ChatColors.system().asSingleColor()
    assertEquals(0xFF, Color.alpha(clampedSemiTransparent))
    assertTrue(SystemChatColor.hasOutgoingTextContrast(clampedSemiTransparent))
    for (mode in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
      val config = Configuration(baseApp.resources.configuration).apply {
        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
      }
      val themedContext = baseApp.createConfigurationContext(config)
      val foreground = ContextCompat.getColor(themedContext, R.color.conversation_outgoing_body_color)
      val visible = ColorUtils.compositeColors(foreground, clampedSemiTransparent)
      assertTrue(ColorUtils.calculateContrast(visible, clampedSemiTransparent) >= 4.5)
    }
  }

  @Test
  fun `automatic Redwood keeps secondary message text readable in light and dark themes`() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val background = ChatColorsPalette.Bubbles.autoDefault.asSingleColor()
    for (mode in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
      val config = Configuration(app.resources.configuration).apply {
        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
      }
      val themedContext = app.createConfigurationContext(config)
      for (colorId in listOf(
        R.color.conversation_item_sent_text_secondary_color,
        R.color.conversation_item_sent_text_primary_color,
        R.color.conversation_outgoing_footer_color,
        R.color.conversation_outgoing_body_color
      )) {
        val foreground = ContextCompat.getColor(themedContext, colorId)
        val visible = ColorUtils.compositeColors(foreground, background)
        assertTrue("Outgoing text must have at least 4.5:1 contrast", ColorUtils.calculateContrast(visible, background) >= 4.5)
      }
    }
  }

  @Test
  fun `malformed stored color falls back to automatic Redwood`() {
    val fallback = ChatColors.forChatColor(ChatColors.Id.BuiltIn, ChatColor.Builder().build())
    assertEquals(ChatColorsPalette.Bubbles.autoDefault, fallback)
  }
}
