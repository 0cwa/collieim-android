package org.thoughtcrime.securesms.conversation.colors

import android.app.Application
import android.content.res.Configuration
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import im.molly.app.base.ApplicationInstance
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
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
    assertEquals(systemColor, system.asSingleColor())
    assertTrue(systemColor != 0)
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
      // Outgoing body and link text use the primary color. Secondary text is used for
      // captions and metadata and has intentionally lower contrast in the app palette.
      for (colorId in listOf(R.color.conversation_item_sent_text_primary_color)) {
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
  fun `system chat color falls back to the Collie palette on unsupported Android`() {
    assertEquals(
      ChatColorsPalette.Bubbles.default.asSingleColor(),
      ChatColors.system().asSingleColor()
    )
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
