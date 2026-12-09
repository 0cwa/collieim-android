/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.hamcrest.Matchers.allOf
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.database.MessageType
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.mms.QuoteModel
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.SignalActivityRule
import org.thoughtcrime.securesms.testing.actions.scrollToDescendant

@RunWith(AndroidJUnit4::class)
class ConversationTextFiltersDeviceTest {

  @get:Rule
  val harness = SignalActivityRule(othersCount = 1, networkEnabled = false)

  @Test
  fun originalMessageCollapsesAndItsQuotedTextRemainsVisible() {
    assumeTrue("Requires TrailBlazer Beta textFilters", CollieFlags.textFilters)
    val author = harness.others.single()
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(author))
    val originalTimestamp = System.currentTimeMillis() - 1_000
    val originalText = "citrus orchard example"
    val replyText = "Thanks for the example"
    val previousRules = SignalStore.settings.globalTextFilters
    val insertedIds = mutableListOf<Long>()

    fun insert(timestamp: Long, body: String, quote: QuoteModel? = null) {
      val message = IncomingMessage(
        type = MessageType.NORMAL,
        from = author,
        sentTimeMillis = timestamp,
        serverTimeMillis = timestamp,
        receivedTimeMillis = timestamp,
        body = body,
        quote = quote
      )
      insertedIds += SignalDatabase.messages.insertMessageInbox(message, threadId).get().messageId
    }

    try {
      SignalStore.settings.globalTextFilters = "citrus"
      insert(originalTimestamp, originalText)
      insert(
        originalTimestamp + 1,
        replyText,
        QuoteModel(
          id = originalTimestamp,
          author = author,
          text = originalText,
          isOriginalMissing = false,
          attachment = null,
          mentions = emptyList(),
          type = QuoteModel.Type.NORMAL,
          bodyRanges = null
        )
      )
      SignalDatabase.threads.setRead(threadId)

      val conversationIntent = ConversationIntents.createBuilder(harness.context, author, threadId).blockingGet().build()
      val instrumentation = InstrumentationRegistry.getInstrumentation()
      ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        scenario.onActivity { activity ->
          val launcherIntent = activity.intent
          instrumentation.callActivityOnNewIntent(activity, Intent(conversationIntent))
          activity.intent = launcherIntent
        }

        scrollToDescendant(R.id.conversation_item_recycler, withText(R.string.ConversationTextFilters__reveal), timeoutMs = 20_000)
        onView(allOf(withId(R.id.filtered_message_reveal_button), withText(R.string.ConversationTextFilters__reveal)))
          .check(matches(isDisplayed()))
        scrollToDescendant(R.id.conversation_item_recycler, withText(replyText), timeoutMs = 20_000)
        onView(withText(replyText)).check(matches(isDisplayed()))
        onView(withText(originalText)).check(matches(isDisplayed()))
      }
    } finally {
      SignalStore.settings.globalTextFilters = previousRules
      insertedIds.asReversed().forEach { SignalDatabase.messages.deleteMessage(it) }
    }
  }
}
