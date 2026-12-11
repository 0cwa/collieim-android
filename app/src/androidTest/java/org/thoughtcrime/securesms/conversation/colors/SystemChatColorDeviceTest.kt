/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.colors

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.hamcrest.Matchers.allOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.MessageId
import org.thoughtcrime.securesms.database.model.ReactionRecord
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.mms.QuoteMissingState
import org.thoughtcrime.securesms.mms.QuoteModel
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.DisableAnimationsRule
import org.thoughtcrime.securesms.testing.SignalActivityRule
import org.thoughtcrime.securesms.testing.actions.scrollToDescendant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 35)
class SystemChatColorDeviceTest {
  @get:Rule
  val harness = SignalActivityRule(othersCount = 1, networkEnabled = false)

  @get:Rule
  val animations = DisableAnimationsRule()

  private val instrumentation = InstrumentationRegistry.getInstrumentation()

  @Test
  fun systemColorRendersAnOutgoingQuoteLinkAndReaction() {
    val recipient = Recipient.resolved(harness.others.single())
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(recipient)
    val autoDefault = ChatColorsPalette.Bubbles.autoDefault
    val systemColor = ChatColors.system()
    val timestamp = System.currentTimeMillis()
    val original = OutgoingMessage.text(recipient, "Original note", expiresIn = 0, sentTimeMillis = timestamp - 1)
    val originalId = SignalDatabase.messages.insertMessageOutbox(original, threadId).messageId
    val quote = QuoteModel(original.sentTimeMillis, harness.self.id, original.body, QuoteMissingState.None, null, null, QuoteModel.Type.NORMAL, null)
    val body = "Reference https://example.com"
    val reply = OutgoingMessage.text(recipient, body, expiresIn = 0, sentTimeMillis = timestamp).copy(outgoingQuote = quote)
    val replyId = SignalDatabase.messages.insertMessageOutbox(reply, threadId).messageId

    try {
      SignalDatabase.messages.markAsSent(originalId)
      SignalDatabase.messages.markAsSent(replyId)
      SignalDatabase.reactions.addReaction(MessageId(replyId), ReactionRecord("👍", recipient.id, timestamp, timestamp))

      val intent = ConversationIntents.createBuilderSync(harness.context, recipient.id, threadId).build()

      SignalDatabase.recipients.setColor(recipient.id, autoDefault)
      ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        openConversation(scenario, intent)
        scrollToDescendant(R.id.conversation_item_recycler, withText(body), timeoutMs = 20_000)
        onView(allOf(withId(R.id.quote_view), isDisplayed())).check(matches(hasDescendant(withText(original.body))))
        onView(allOf(withId(R.id.reactions_view), isDisplayed())).check(matches(isDisplayed()))
        withScreenSecurityTemporarilyDisabled(scenario) {
          captureScreenshot(scenario, "00-before-auto-default-conversation")
        }
      }

      SignalDatabase.recipients.setColor(recipient.id, systemColor)
      val selected = Recipient.resolved(recipient.id).chatColors
      assertEquals(ChatColors.Id.System, selected.id)
      val accent = SystemChatColor.clampForOutgoingContrast(
        harness.context.getColor(android.R.color.system_accent1_700)
      )
      assertEquals(accent, selected.asSingleColor())

      ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        openConversation(scenario, intent)
        scrollToDescendant(R.id.conversation_item_recycler, withText(body), timeoutMs = 20_000)
        onView(allOf(withId(R.id.quote_view), isDisplayed())).check(matches(hasDescendant(withText(original.body))))
        onView(allOf(withId(R.id.reactions_view), isDisplayed())).check(matches(isDisplayed()))
        onView(withText(body)).check { view, noMatch ->
          if (noMatch != null) throw noMatch
          val text = view as TextView
          assertTrue(ColorUtils.calculateContrast(text.currentTextColor, accent) >= 4.5)
          assertTrue(ColorUtils.calculateContrast(text.linkTextColors.defaultColor, accent) >= 4.5)
        }
        withScreenSecurityTemporarilyDisabled(scenario) {
          captureScreenshot(scenario, "01-system-chat-color-conversation")
        }
      }
    } finally {
      SignalDatabase.messages.deleteMessage(replyId)
      SignalDatabase.messages.deleteMessage(originalId)
      SignalDatabase.recipients.clearColor(recipient.id)
    }
  }

  private fun openConversation(
    scenario: ActivityScenario<MainActivity>,
    intent: Intent,
    timeoutMs: Long = 20_000
  ) {
    scenario.onActivity {
      val launcherIntent = it.intent
      instrumentation.callActivityOnNewIntent(it, Intent(intent))
      it.intent = launcherIntent
    }
    val deadline = SystemClock.uptimeMillis() + timeoutMs
    val recyclerReady = AtomicBoolean(false)
    while (SystemClock.uptimeMillis() < deadline) {
      scenario.onActivity { activity ->
        val recycler = activity.findViewById<View>(R.id.conversation_item_recycler)
        recyclerReady.set(recycler != null && recycler.isShown && recycler.isLaidOut && recycler.width > 0 && recycler.height > 0)
      }
      if (recyclerReady.get()) {
        break
      }
      instrumentation.waitForIdleSync()
      SystemClock.sleep(100)
    }
    onView(withId(R.id.conversation_item_recycler)).check(matches(isDisplayed()))
  }

  private fun <T : Activity> withScreenSecurityTemporarilyDisabled(
    scenario: ActivityScenario<T>,
    block: () -> Unit
  ) {
    val hadSecureFlag = AtomicBoolean()
    scenario.onActivity { activity ->
      hadSecureFlag.set(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
      activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
    try {
      block()
    } finally {
      scenario.onActivity { activity ->
        if (hadSecureFlag.get()) {
          activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
          activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
      }
    }
  }

  private fun <T : Activity> awaitScreenshotFrame(scenario: ActivityScenario<T>) {
    instrumentation.waitForIdleSync()

    val frameCommitted = CountDownLatch(1)
    val callback = Runnable { frameCommitted.countDown() }
    scenario.onActivity { activity ->
      val decor = activity.window.decorView
      assertTrue("Conversation must use hardware rendering for frame capture", decor.isHardwareAccelerated)
      decor.viewTreeObserver.registerFrameCommitCallback(callback)
      decor.postInvalidateOnAnimation()
    }
    try {
      assertTrue("Conversation did not submit its rendered frame", frameCommitted.await(15, TimeUnit.SECONDS))
    } finally {
      scenario.onActivity { activity ->
        val observer = activity.window.decorView.viewTreeObserver
        if (observer.isAlive) observer.unregisterFrameCommitCallback(callback)
      }
    }
    instrumentation.uiAutomation.waitForIdle(500, 5_000)
  }

  private fun <T : Activity> captureScreenshot(
    scenario: ActivityScenario<T>,
    name: String
  ) {
    awaitScreenshotFrame(scenario)
    val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) {
      "Could not capture System chat color screenshot $name"
    }
    val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/collie-system-chat-color/"
    try {
      scenario.onActivity { activity ->
        val resolver = activity.contentResolver
        resolver.delete(
          MediaStore.Downloads.EXTERNAL_CONTENT_URI,
          "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
          arrayOf("$name.png", relativePath)
        )
        val uri = checkNotNull(
          resolver.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
              put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.png")
              put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
              put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
              put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
          )
        )
        checkNotNull(resolver.openOutputStream(uri)).use {
          assertTrue("Could not encode System chat color screenshot $name", bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
      }
    } finally {
      bitmap.recycle()
    }
  }
}
