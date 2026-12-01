/*
 * Copyright 2026 0cwa
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.translation

import android.content.Intent
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.Visibility
import androidx.test.espresso.matcher.ViewMatchers.hasSibling
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withEffectiveVisibility
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.containsString
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.database.MessageType
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.SignalActivityRule
import org.thoughtcrime.securesms.testing.actions.scrollToDescendant

/** Requires the approved Collieglot APK with its verified es → en pack and grant already installed. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 35)
class InlineTranslationDeviceTest {
  @get:Rule
  val harness = SignalActivityRule(othersCount = 1)

  @Test
  fun originalStaysVisibleWhenOfflineTranslationIsEnabledAndTurnedOff() {
    assumeTrue("Run against the explicitly pinned development artifacts", CollieglotIdentity.configured)
    assertTrue("Install the approved Collieglot APK first", CollieglotIdentity(harness.context).service() != null)
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val from = harness.others.single()
    val preferences = InlineTranslationPreferences(harness.context, from)
    assertNull(preferences.read())
    SignalDatabase.recipients.setProfileSharing(from, true)
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(from))
    val now = System.currentTimeMillis()
    val disappearing = insert(from, threadId, now - 2, "Un mensaje temporal.", expiresIn = 60 * 60 * 1000)
    val viewOnce = insert(from, threadId, now - 1, "Un mensaje de una sola vista.", viewOnce = true)
    val ordinary = insert(from, threadId, now, "Buenos días.")
    SignalDatabase.threads.setRead(threadId)

    try {
      assertNull(InlineTranslationMessage.from(SignalDatabase.messages.getMessageRecord(disappearing)))
      assertNull(InlineTranslationMessage.from(SignalDatabase.messages.getMessageRecord(viewOnce)))
      val intent = ConversationIntents.createBuilder(harness.context, from, threadId).blockingGet().build()
      val original = withText("Buenos días.")
      val translation = allOf<View>(withId(R.id.conversation_item_translation), hasSibling(original))

      ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        scenario.onActivity { activity ->
          val previousIntent = activity.intent
          instrumentation.callActivityOnNewIntent(activity, Intent(intent))
          activity.intent = previousIntent
        }

        scrollToDescendant(R.id.conversation_item_recycler, original, timeoutMs = 20_000)
        onView(translation).check(matches(withEffectiveVisibility(Visibility.GONE)))

        instrumentation.runOnMainSync { preferences.write(TranslationDirection("es", "en")) }
        scrollToDescendant(
          R.id.conversation_item_recycler,
          allOf(translation, isDisplayed(), withText(containsString("Good morning"))),
          timeoutMs = 30_000
        )
        onView(original).check(matches(isDisplayed()))

        instrumentation.runOnMainSync { preferences.write(null) }
        onView(translation).check(matches(withEffectiveVisibility(Visibility.GONE)))
        onView(original).check(matches(isDisplayed()))
      }
    } finally {
      instrumentation.runOnMainSync { preferences.write(null) }
      listOf(disappearing, viewOnce, ordinary).forEach { SignalDatabase.messages.deleteMessage(it) }
    }
  }

  private fun insert(from: RecipientId, threadId: Long, time: Long, body: String, expiresIn: Long = 0, viewOnce: Boolean = false): Long {
    val message = IncomingMessage(
      type = MessageType.NORMAL,
      from = from,
      sentTimeMillis = time,
      serverTimeMillis = time,
      receivedTimeMillis = time,
      body = body,
      expiresIn = expiresIn,
      isViewOnce = viewOnce
    )
    return SignalDatabase.messages.insertMessageInbox(message, threadId).get().messageId
  }
}
