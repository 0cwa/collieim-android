/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.starred

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import androidx.appcompat.widget.Toolbar
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.ScreenLockController
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.database.MessageType
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.profiles.ProfileName
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.DisableAnimationsRule
import org.thoughtcrime.securesms.testing.SignalActivityRule
import org.thoughtcrime.securesms.testing.actions.scrollToDescendant
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Verifies the Starred Messages UX polish flows on API 35 and captures running-app screenshots
 * of the chat-list overflow menu, conversation overflow menu, and inline unstar control.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 35, maxSdkVersion = 35)
class StarredMessagesUxScreenshotTest {

  @get:Rule(order = 0)
  val animations = DisableAnimationsRule()

  @get:Rule(order = 1)
  val harness = SignalActivityRule(othersCount = 1, createGroup = false, networkEnabled = false)

  @get:Rule(order = 2)
  val compose = createEmptyComposeRule()

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context get() = harness.context

  @Test
  fun chatListOverflowMenuShowsStarredMessagesWithoutLabsSuffix() {
    withStarredFixture { _, _ ->
      val starredLabel = context.getString(R.string.StarredMessagesActivity__starred_messages)
      val moreOptionsDesc = context.getString(R.string.MainToolbar__more_options_content_description)

      ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        compose.waitUntil(15_000) {
          compose.onAllNodesWithContentDescription(moreOptionsDesc).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(moreOptionsDesc).performClick()
        compose.waitUntil(10_000) {
          compose.onAllNodesWithText(starredLabel).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(starredLabel).assertIsDisplayed()
        assertTrue(
          "Overflow menu must not show (Labs) suffix",
          compose.onAllNodesWithText("$starredLabel (Labs)").fetchSemanticsNodes().isEmpty()
        )
        capture(scenario, "01-chat-list-overflow-menu.png", awaitCompose = true)
      }
    }
  }

  @Test
  fun conversationOverflowMenuShowsStarredMessagesEntry() {
    withStarredFixture { contactId, threadId ->
      val starredLabel = context.getString(R.string.StarredMessagesActivity__starred_messages)
      val device = UiDevice.getInstance(instrumentation)
      val conversationIntent = ConversationIntents.createBuilderSync(context, contactId, threadId).build()

      ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        scenario.onActivity { activity ->
          val launcherIntent = activity.intent
          instrumentation.callActivityOnNewIntent(activity, Intent(conversationIntent))
          activity.intent = launcherIntent
        }

        scrollToDescendant(R.id.conversation_item_recycler, withText("Sounds great, see you there!"), timeoutMs = 20_000)

        var lastMenuSummary = "<no toolbar>"
        val menuFound = waitUntil(15_000) {
          var found = false
          scenario.onActivity { activity ->
            val toolbar = activity.findViewById<Toolbar>(R.id.toolbar)
            if (toolbar != null) {
              val items = (0 until toolbar.menu.size()).map { idx ->
                val mi = toolbar.menu.getItem(idx)
                "${mi.title}(vis=${mi.isVisible})"
              }
              lastMenuSummary = items.joinToString(", ")
              val item = toolbar.menu.findItem(R.id.menu_starred_messages)
              found = item != null && item.isVisible
            }
          }
          found
        }
        assertTrue("Expected conversation toolbar with Starred messages item (last=$lastMenuSummary)", menuFound)

        scenario.onActivity { activity ->
          val toolbar = requireNotNull(activity.findViewById<Toolbar>(R.id.toolbar))
          assertTrue("Expected overflow menu to open", toolbar.showOverflowMenu())
        }
        assertTrue(
          "Expected Starred messages entry in conversation overflow menu",
          device.wait(Until.hasObject(By.text(starredLabel)), 10_000)
        )
        capture(scenario, "02-conversation-overflow-menu.png")
      }
    }
  }

  @Test
  fun starredMessagesScreenShowsAndActivatesInlineUnstarButton() {
    withStarredFixture { _, threadId ->
      assertEquals(2, SignalDatabase.messages.getStarredMessageCount(threadId))

      ActivityScenario.launch<StarredMessagesActivity>(
        StarredMessagesActivity.createIntent(context, threadId)
      ).use { scenario ->
        compose.waitUntil(15_000) {
          var ready = false
          scenario.onActivity { activity ->
            val unstarButton = activity.findViewById<ImageButton>(R.id.conversation_item_starred_unstar_button)
            ready = unstarButton != null && unstarButton.isShown
          }
          ready
        }
        capture(scenario, "03-starred-messages-inline-unstar.png", awaitCompose = true)

        scenario.onActivity { activity ->
          val unstarButton = activity.findViewById<ImageButton>(R.id.conversation_item_starred_unstar_button)
          assertNotNull("Expected inline unstar button in view hierarchy", unstarButton)
          assertEquals(View.VISIBLE, unstarButton.visibility)
          assertEquals("Unstar", unstarButton.contentDescription?.toString())
          assertTrue("Expected inline unstar click to be handled", unstarButton.performClick())
        }

        compose.waitUntil(10_000) {
          SignalDatabase.messages.getStarredMessageCount(threadId) == 1
        }
      }
    }
  }

  private fun withStarredFixture(block: (RecipientId, Long) -> Unit) {
    val contactId = harness.others.first()
    val previousScreenSecurity = SignalStore.settings.isScreenSecurityEnabled
    val previousAutoLock = ScreenLockController.autoLock
    val previousLockAtStart = ScreenLockController.lockScreenAtStart
    val previousStarredEnabled = SignalStore.labs.starredMessages
    val insertedMessageIds = mutableListOf<Long>()

    try {
      SignalStore.settings.isScreenSecurityEnabled = false
      ScreenLockController.enableAutoLock(false)
      ScreenLockController.lockScreenAtStart = false
      SignalStore.labs.starredMessages = true

      SignalDatabase.recipients.setProfileName(contactId, ProfileName.fromParts("Alex", ""))
      SignalDatabase.recipients.setProfileSharing(contactId, true)
      SignalDatabase.recipients.setBlocked(contactId, false, 0L)

      val contact = Recipient.resolved(contactId)
      val now = System.currentTimeMillis()
      val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(contact)
      val msg1 = insertMessage(contactId, threadId, now - 3_000L, "Meet at the north trailhead at 8:00")
      val msg2 = insertMessage(contactId, threadId, now - 2_000L, "Packing list confirmed for Saturday")
      val outgoing = OutgoingMessage.text(contact, "Sounds great, see you there!", expiresIn = 0, sentTimeMillis = now - 1_000L)
      val outgoingId = SignalDatabase.messages.insertMessageOutbox(outgoing, threadId).messageId
      SignalDatabase.messages.markAsSent(outgoingId)
      SignalDatabase.threads.setRead(threadId)
      insertedMessageIds += listOf(msg1, msg2, outgoingId)
      SignalDatabase.messages.setStarred(setOf(msg1, msg2), true)

      block(contactId, threadId)
    } finally {
      for (id in insertedMessageIds) {
        runCatching { SignalDatabase.messages.deleteMessage(id) }
      }
      SignalStore.labs.starredMessages = previousStarredEnabled
      SignalStore.settings.isScreenSecurityEnabled = previousScreenSecurity
      ScreenLockController.enableAutoLock(previousAutoLock)
      ScreenLockController.lockScreenAtStart = previousLockAtStart
    }
  }

  private fun insertMessage(senderId: RecipientId, threadId: Long, sentTime: Long, body: String): Long {
    val message = IncomingMessage(
      type = MessageType.NORMAL,
      from = senderId,
      sentTimeMillis = sentTime,
      serverTimeMillis = sentTime,
      receivedTimeMillis = sentTime,
      body = body
    )
    return SignalDatabase.messages.insertMessageInbox(message, threadId).get().messageId
  }

  private fun waitUntil(timeoutMs: Long, predicate: () -> Boolean): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
      if (predicate()) return true
      Thread.sleep(100)
    }
    return predicate()
  }

  private fun <T : Activity> capture(scenario: ActivityScenario<T>, name: String, awaitCompose: Boolean = false) {
    if (awaitCompose) {
      compose.waitForIdle()
    }
    instrumentation.waitForIdleSync()
    val frameCommitted = CountDownLatch(1)
    scenario.onActivity { activity ->
      assertEquals(
        "Screen security is disabled only for evidence capture",
        0,
        activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE
      )
      val view = activity.window.decorView
      assertTrue("Evidence capture requires an attached hardware-rendered window", view.isAttachedToWindow && view.isHardwareAccelerated)
      view.viewTreeObserver.registerFrameCommitCallback { frameCommitted.countDown() }
      view.invalidate()
    }
    assertTrue("Frame must commit before capture", frameCommitted.await(5, TimeUnit.SECONDS))

    val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
    try {
      var visible = 0
      for (y in 0 until screenshot.height step 8) {
        for (x in 0 until screenshot.width step 8) {
          if (screenshot.getPixel(x, y) != Color.BLACK) visible++
        }
      }
      assertTrue("The screenshot must contain actual app content", visible > 100)
      val additionalOutput = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let(::File)
      for (parent in listOfNotNull(context.getExternalFilesDir(null), additionalOutput).distinct()) {
        val directory = File(parent, "starred-messages")
        assertTrue(directory.isDirectory || directory.mkdirs())
        File(directory, name).outputStream().use { output ->
          assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
      }
    } finally {
      screenshot.recycle()
    }
  }
}
