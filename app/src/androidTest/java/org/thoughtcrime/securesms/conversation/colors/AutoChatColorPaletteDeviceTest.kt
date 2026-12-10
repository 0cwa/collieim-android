/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.colors

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.graphics.ColorUtils
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.conversation.v2.ConversationFragment
import org.thoughtcrime.securesms.conversation.v2.ConversationViewModel
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.keyvalue.SettingsValues
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.DisableAnimationsRule
import org.thoughtcrime.securesms.testing.SignalActivityRule
import org.thoughtcrime.securesms.testing.actions.scrollToDescendant
import org.thoughtcrime.securesms.util.DynamicTheme
import org.thoughtcrime.securesms.util.ThemePalettes
import org.thoughtcrime.securesms.wallpaper.SingleColorChatWallpaper

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 35)
class AutoChatColorPaletteDeviceTest {

  @get:Rule
  val harness = SignalActivityRule(othersCount = 1, networkEnabled = false)

  @get:Rule
  val animations = DisableAnimationsRule()

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context get() = harness.context

  @Test
  fun autoChatBubbleColorsFollowPaletteAndIsolateWallpaper() {
    val recipient = Recipient.resolved(harness.others.single())
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(recipient)
    val timestamp = System.currentTimeMillis()
    val body = "Auto chat color palette check"
    val outgoing = OutgoingMessage.text(recipient, body, expiresIn = 0, sentTimeMillis = timestamp)
    val messageId = SignalDatabase.messages.insertMessageOutbox(outgoing, threadId).messageId

    val previousScreenSecurity = SignalStore.settings.isScreenSecurityEnabled
    val previousTheme = SignalStore.settings.theme
    val previousDynamicColors = SignalStore.settings.isDynamicColorsEnabled
    val previousPalette = ThemePalettes.storedId(context)
    val previousNightMode = AppCompatDelegate.getDefaultNightMode()
    val previousGlobalChatColors = SignalStore.chatColors.chatColors
    val previousGlobalWallpaper = SignalStore.wallpaper.wallpaper

    try {
      SignalStore.settings.isScreenSecurityEnabled = false
      SignalStore.chatColors.chatColors = null
      SignalStore.wallpaper.wallpaper = null
      SignalDatabase.recipients.clearColor(recipient.id)
      SignalDatabase.recipients.setWallpaper(recipient.id, null, false)
      SignalDatabase.messages.markAsSent(messageId)

      // 1. Collie palette + Light theme -> #6F270F
      applyAppearance(SettingsValues.Theme.LIGHT, ThemePalettes.COLLIE)
      val collieExpected = 0xFF6F270F.toInt()
      assertResolvedAutoColor(recipient.id, collieExpected)

      val openConversationIntent = ConversationIntents.createBuilderSync(context, recipient.id, threadId).build()
      ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        openConversation(scenario, openConversationIntent)
        verifyConversationBubbleAndCapture(
          scenario = scenario,
          body = body,
          expectedColor = collieExpected,
          fileName = "01-collie-light-conversation.png"
        )

        // 2. Switch palette to teal_vibrant (Light theme) and recreate -> #006B5F
        val tealExpected = 0xFF006B5F.toInt()
        instrumentation.runOnMainSync {
          SignalStore.settings.setColorPalette("teal_vibrant")
        }
        assertResolvedAutoColor(recipient.id, tealExpected)

        scenario.recreate()
        ensureConversationOpen(scenario, openConversationIntent)
        verifyConversationBubbleAndCapture(
          scenario = scenario,
          body = body,
          expectedColor = tealExpected,
          fileName = "02-teal-light-conversation.png"
        )
      }

      // 3. Switch palette to blue_tonal_spot + Dark theme -> #2F4578
      applyAppearance(SettingsValues.Theme.DARK, "blue_tonal_spot")
      val blueDarkExpected = 0xFF2F4578.toInt()
      assertResolvedAutoColor(recipient.id, blueDarkExpected)

      ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        openConversation(scenario, openConversationIntent)
        verifyConversationBubbleAndCapture(
          scenario = scenario,
          body = body,
          expectedColor = blueDarkExpected,
          fileName = "03-blue-dark-conversation.png"
        )
      }

      // 4. Built-in wallpaper (NAVY) while teal_vibrant is active -> wallpaper-derived BLUE, NOT teal_vibrant
      applyAppearance(SettingsValues.Theme.LIGHT, "teal_vibrant")
      SignalDatabase.recipients.setWallpaper(recipient.id, SingleColorChatWallpaper.NAVY, false)

      val wallpaperExpected = ChatColorsPalette.Bubbles.BLUE.withId(ChatColors.Id.Auto)
      val tealLightColor = 0xFF006B5F.toInt()
      val wallpaperResolved = Recipient.resolved(recipient.id).chatColors
      assertEquals(ChatColors.Id.Auto, wallpaperResolved.id)
      assertEquals(wallpaperExpected, wallpaperResolved)
      assertNotEquals(tealLightColor, wallpaperResolved.asSingleColor())

      val wallpaperIntent = ConversationIntents.createBuilderSync(context, recipient.id, threadId).build()
      ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        openConversation(scenario, wallpaperIntent)
        verifyConversationBubbleAndCapture(
          scenario = scenario,
          body = body,
          expectedColor = wallpaperExpected.asSingleColor(),
          fileName = "04-wallpaper-isolated-conversation.png"
        )
      }
    } finally {
      SignalDatabase.messages.deleteMessage(messageId)
      SignalDatabase.recipients.clearColor(recipient.id)
      SignalDatabase.recipients.setWallpaper(recipient.id, null, false)
      SignalStore.chatColors.chatColors = previousGlobalChatColors
      SignalStore.wallpaper.wallpaper = previousGlobalWallpaper
      instrumentation.runOnMainSync {
        SignalStore.settings.isScreenSecurityEnabled = previousScreenSecurity
        SignalStore.settings.setTheme(previousTheme, previousDynamicColors)
        ThemePalettes.setStoredId(context, previousPalette)
        AppCompatDelegate.setDefaultNightMode(previousNightMode)
        DynamicTheme.setDefaultDayNightMode(context)
      }
    }
  }

  private fun applyAppearance(theme: SettingsValues.Theme, paletteId: String) {
    instrumentation.runOnMainSync {
      SignalStore.settings.setTheme(theme, false)
      SignalStore.settings.setColorPalette(paletteId)
      DynamicTheme.setDefaultDayNightMode(context)
    }
    instrumentation.waitForIdleSync()
  }

  private fun assertResolvedAutoColor(recipientId: org.signal.core.models.recipients.RecipientId, expectedColor: Int) {
    val resolved = Recipient.resolved(recipientId).chatColors
    assertEquals(ChatColors.Id.Auto, resolved.id)
    assertEquals(expectedColor, resolved.asSingleColor())
  }

  private fun openConversation(scenario: ActivityScenario<MainActivity>, conversationIntent: Intent) {
    scenario.onActivity { activity ->
      activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
      val launcherIntent = activity.intent
      instrumentation.callActivityOnNewIntent(activity, Intent(conversationIntent))
      activity.intent = launcherIntent
    }
    instrumentation.waitForIdleSync()
    awaitConversationRecycler(scenario)
  }

  private fun ensureConversationOpen(scenario: ActivityScenario<MainActivity>, conversationIntent: Intent) {
    var hasConversation = false
    scenario.onActivity { activity ->
      activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
      hasConversation = findConversationFragment(activity.supportFragmentManager) != null
    }
    if (!hasConversation) {
      openConversation(scenario, conversationIntent)
    } else {
      awaitConversationRecycler(scenario)
    }
  }

  private fun awaitConversationRecycler(scenario: ActivityScenario<MainActivity>, timeoutMs: Long = 20_000L) {
    val deadline = SystemClock.uptimeMillis() + timeoutMs
    while (SystemClock.uptimeMillis() < deadline) {
      var ready = false
      scenario.onActivity { activity ->
        val recycler = activity.findViewById<View>(R.id.conversation_item_recycler)
        ready = recycler != null &&
          recycler.isAttachedToWindow &&
          recycler.isShown &&
          recycler.isLaidOut &&
          recycler.width > 0 &&
          recycler.height > 0
      }
      if (ready) {
        return
      }
      instrumentation.waitForIdleSync()
      SystemClock.sleep(100)
    }
    throw AssertionError("Timed out waiting for conversation_item_recycler to be attached and laid out.")
  }

  private fun verifyConversationBubbleAndCapture(
    scenario: ActivityScenario<MainActivity>,
    body: String,
    expectedColor: Int,
    fileName: String
  ) {
    var windowWasSecure = false
    scenario.onActivity { activity ->
      windowWasSecure = (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
      activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    try {
      scrollToDescendant(R.id.conversation_item_recycler, withText(body), timeoutMs = 20_000)
      awaitConversationChatColor(scenario, expectedColor)
      onView(withText(body)).check { view, noMatch ->
        if (noMatch != null) throw noMatch
        val text = view as TextView
        val visibleText = ColorUtils.compositeColors(text.currentTextColor, expectedColor)
        assertTrue(
          "Outgoing text contrast must be >= 4.5:1 against ${expectedColor.toUInt().toString(16)}",
          ColorUtils.calculateContrast(visibleText, expectedColor) >= 4.5
        )
      }
      instrumentation.waitForIdleSync()
      captureScreenshot(fileName)
    } finally {
      if (windowWasSecure) {
        scenario.onActivity { activity ->
          activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
      }
    }
  }

  private fun awaitConversationChatColor(scenario: ActivityScenario<MainActivity>, expectedColor: Int) {
    val deadline = SystemClock.uptimeMillis() + 10_000L
    var lastSeen: Int? = null
    while (SystemClock.uptimeMillis() < deadline) {
      scenario.onActivity { activity ->
        val fragment = findConversationFragment(activity.supportFragmentManager)
        if (fragment != null) {
          val vm = ViewModelProvider(fragment)[ConversationViewModel::class.java]
          lastSeen = vm.chatColorsSnapshot.chatColors?.asSingleColor()
        }
      }
      if (lastSeen == expectedColor) {
        return
      }
      SystemClock.sleep(100)
    }
    assertEquals("Timed out waiting for ConversationViewModel chatColorsSnapshot", expectedColor, lastSeen)
  }

  private fun findConversationFragment(fragmentManager: FragmentManager): ConversationFragment? {
    for (fragment: Fragment in fragmentManager.fragments) {
      if (fragment is ConversationFragment) {
        return fragment
      }
      if (fragment.isAdded) {
        val nested = findConversationFragment(fragment.childFragmentManager)
        if (nested != null) {
          return nested
        }
      }
    }
    return null
  }

  private fun captureScreenshot(fileName: String) {
    val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
    val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/auto-chat-colors/"
    val resolver = context.contentResolver
    try {
      resolver.delete(
        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
        "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
        arrayOf(fileName, relativePath)
      )
      val uri = checkNotNull(
        resolver.insert(
          MediaStore.Downloads.EXTERNAL_CONTENT_URI,
          ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
          }
        )
      )
      try {
        checkNotNull(resolver.openOutputStream(uri)).use { out ->
          check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
        }
        check(
          resolver.update(
            uri,
            ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
            null,
            null
          ) == 1
        )
      } catch (failure: Exception) {
        resolver.delete(uri, null, null)
        throw failure
      }
    } finally {
      bitmap.recycle()
    }
  }
}
