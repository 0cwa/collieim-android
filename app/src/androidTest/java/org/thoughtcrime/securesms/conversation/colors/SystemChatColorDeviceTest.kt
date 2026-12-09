/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.colors

import android.content.Intent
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
import org.thoughtcrime.securesms.mms.QuoteModel
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.DisableAnimationsRule
import org.thoughtcrime.securesms.testing.SignalActivityRule
import org.thoughtcrime.securesms.testing.actions.scrollToDescendant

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
    val systemColor = ChatColors.system()
    val timestamp = System.currentTimeMillis()
    val original = OutgoingMessage.text(recipient, "Original note", expiresIn = 0, sentTimeMillis = timestamp - 1)
    val originalId = SignalDatabase.messages.insertMessageOutbox(original, threadId).messageId
    val quote = QuoteModel(original.sentTimeMillis, harness.self.id, original.body, false, null, null, QuoteModel.Type.NORMAL, null)
    val body = "Reference https://example.com"
    val reply = OutgoingMessage.text(recipient, body, expiresIn = 0, sentTimeMillis = timestamp).copy(outgoingQuote = quote)
    val replyId = SignalDatabase.messages.insertMessageOutbox(reply, threadId).messageId

    try {
      SignalDatabase.recipients.setColor(recipient.id, systemColor)
      SignalDatabase.messages.markAsSent(originalId)
      SignalDatabase.messages.markAsSent(replyId)
      SignalDatabase.reactions.addReaction(MessageId(replyId), ReactionRecord("👍", recipient.id, timestamp, timestamp))
      val selected = Recipient.resolved(recipient.id).chatColors
      assertEquals(ChatColors.Id.System, selected.id)
      val accent = SystemChatColor.clampForOutgoingContrast(
        harness.context.getColor(android.R.color.system_accent1_700)
      )
      assertEquals(accent, selected.asSingleColor())

      val intent = ConversationIntents.createBuilderSync(harness.context, recipient.id, threadId).build()
      ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        scenario.onActivity {
          val launcherIntent = it.intent
          instrumentation.callActivityOnNewIntent(it, Intent(intent))
          it.intent = launcherIntent
        }
        scrollToDescendant(R.id.conversation_item_recycler, withText(body), timeoutMs = 20_000)
        onView(allOf(withId(R.id.quote_view), isDisplayed())).check(matches(hasDescendant(withText(original.body))))
        onView(allOf(withId(R.id.reactions_view), isDisplayed())).check(matches(isDisplayed()))
        onView(withText(body)).check { view, noMatch ->
          if (noMatch != null) throw noMatch
          val text = view as TextView
          assertTrue(ColorUtils.calculateContrast(text.currentTextColor, accent) >= 4.5)
          assertTrue(ColorUtils.calculateContrast(text.linkTextColors.defaultColor, accent) >= 4.5)
        }
      }
    } finally {
      SignalDatabase.messages.deleteMessage(replyId)
      SignalDatabase.messages.deleteMessage(originalId)
      SignalDatabase.recipients.clearColor(recipient.id)
    }
  }
}
