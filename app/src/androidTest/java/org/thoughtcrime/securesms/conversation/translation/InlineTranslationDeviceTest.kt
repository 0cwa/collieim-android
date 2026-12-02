/*
 * Copyright 2026 0cwa
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.translation

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.TextView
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
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.collie.translation.ipc.v1.CapabilityChangeEvent
import org.collie.translation.ipc.v1.ITranslationCallback
import org.collie.translation.ipc.v1.ITranslationProvider
import org.collie.translation.ipc.v1.SubmitAck
import org.collie.translation.ipc.v1.TranslationContract
import org.collie.translation.ipc.v1.TranslationRequest
import org.collie.translation.ipc.v1.TranslationResult
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.containsString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.Hex
import org.thoughtcrime.securesms.BuildConfig
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.components.settings.conversation.ConversationSettingsActivity
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.conversation.v2.ConversationAdapterV2
import org.thoughtcrime.securesms.database.MessageType
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.SignalActivityRule
import org.thoughtcrime.securesms.testing.actions.scrollToDescendant
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/** API 35 tests for the pinned development APKs and their supported provider states. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 35)
class InlineTranslationDeviceTest {
  @get:Rule
  val harness = SignalActivityRule(othersCount = 1, networkEnabled = false)

  @Test
  fun originalStaysVisibleWhenOfflineTranslationIsEnabledAndTurnedOff() {
    assumeTrue("Run against the explicitly pinned development artifacts", CollieglotIdentity.configured)
    assertTrue("Install the approved Collieglot APK first", CollieglotIdentity(harness.context).service() != null)
    val fixture = routeFixture()
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val from = harness.others.single()
    val preferences = InlineTranslationPreferences(harness.context, from)
    assertNull(preferences.read())
    SignalDatabase.recipients.setProfileSharing(from, true)
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(from))
    val now = System.currentTimeMillis()
    val disappearing = insert(from, threadId, now - 2, "Un mensaje temporal.", expiresIn = 60 * 60 * 1000)
    val viewOnce = insert(from, threadId, now - 1, "Un mensaje de una sola vista.", viewOnce = true)
    val ordinary = insert(from, threadId, now, fixture.original)
    SignalDatabase.threads.setRead(threadId)
    val capture = InstrumentationRegistry.getArguments().getString("collieglotCapture") == "true"
    val previousScreenSecurity = SignalStore.settings.isScreenSecurityEnabled

    try {
      if (capture) instrumentation.runOnMainSync { SignalStore.settings.isScreenSecurityEnabled = false }
      assertNull(InlineTranslationMessage.from(SignalDatabase.messages.getMessageRecord(disappearing)))
      assertNull(InlineTranslationMessage.from(SignalDatabase.messages.getMessageRecord(viewOnce)))
      val intent = ConversationIntents.createBuilder(harness.context, from, threadId).blockingGet().build()
      val original = withText(fixture.original)
      val translation = allOf<View>(withId(R.id.conversation_item_translation), hasSibling(original))

      ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        openConversation(scenario, intent)
        scrollToDescendant(R.id.conversation_item_recycler, original, timeoutMs = 20_000)
        onView(translation).check(matches(withEffectiveVisibility(Visibility.GONE)))
        if (capture) captureState("off")
      }

      enableDirectionThroughSettings(from, fixture.direction)
      assertEquals(fixture.direction, preferences.read())
      ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        openConversation(scenario, intent)
        scrollToDescendant(R.id.conversation_item_recycler, original, timeoutMs = 20_000)
        waitUntil("The visible message did not show an offline translation", 30_000) {
          var translated = false
          onView(translation).check { view, _ ->
            translated = allOf(isDisplayed(), withText(containsString(fixture.expected))).matches(view)
          }
          translated
        }
        onView(original).check(matches(isDisplayed()))
        onView(allOf(withId(R.id.conversation_item_translation), isDisplayed())).check { view, error ->
          if (error != null) throw error
          val translated = view as TextView
          val bubble = translated.parent as View
          val body = bubble.findViewById<TextView>(R.id.conversation_item_body)
          val footer = (bubble.parent as View).findViewById<TextView>(R.id.conversation_item_footer_date)
          assertEquals(body.currentTextColor, translated.currentTextColor)
          val translationPosition = IntArray(2).also(translated::getLocationOnScreen)
          val footerPosition = IntArray(2).also(footer::getLocationOnScreen)
          val lineBottom = translated.layout.getLineBottom(translated.lineCount - 1)
          assertTrue("The timestamp must sit below the translation text", translationPosition[1] + translated.totalPaddingTop + lineBottom <= footerPosition[1])
        }
        if (capture) captureState("translated")

        instrumentation.runOnMainSync { preferences.write(null) }
        onView(translation).check(matches(withEffectiveVisibility(Visibility.GONE)))
        onView(original).check(matches(isDisplayed()))
      }
    } finally {
      instrumentation.runOnMainSync {
        preferences.write(null)
        if (capture) SignalStore.settings.isScreenSecurityEnabled = previousScreenSecurity
      }
      listOf(disappearing, viewOnce, ordinary).forEach { SignalDatabase.messages.deleteMessage(it) }
    }
  }

  private fun openConversation(scenario: ActivityScenario<MainActivity>, intent: Intent) {
    scenario.onActivity { activity ->
      val previousIntent = activity.intent
      InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(activity, Intent(intent))
      activity.intent = previousIntent
    }
    waitUntil("The synthetic conversation did not open", 20_000) {
      var isReady = false
      scenario.onActivity { activity ->
        isReady = activity.findViewById<View>(R.id.conversation_item_recycler)?.isShown == true
      }
      isReady
    }
  }

  private fun waitUntil(failure: String, timeoutMs: Long, condition: () -> Boolean) {
    val deadline = SystemClock.uptimeMillis() + timeoutMs
    do {
      if (condition()) return
      SystemClock.sleep(50)
    } while (SystemClock.uptimeMillis() < deadline)
    throw AssertionError(failure)
  }

  private fun captureState(state: String) {
    InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply { putString("collieglotCaptureState", state) })
    SystemClock.sleep(8_000)
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun optingOutDiscardsARealReplyArrivingBeforeAcknowledgement() {
    assumeTrue("Run against the explicitly pinned development artifacts", CollieglotIdentity.configured)
    assertTrue("Install the approved Collieglot APK first", CollieglotIdentity(harness.context).service() != null)
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val from = harness.others.single()
    val preferences = InlineTranslationPreferences(harness.context, from)
    assertNull(preferences.read())
    SignalDatabase.recipients.setProfileSharing(from, true)
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(from))
    val now = System.currentTimeMillis()
    val primer = insert(from, threadId, now - 1, "Buenos días.")
    val messages = mutableListOf(primer)
    val accepted = CountDownLatch(1)
    val replyReceived = CountDownLatch(1)
    val releaseAcknowledgement = CountDownLatch(1)
    val acknowledgementReturned = CountDownLatch(1)

    try {
      SignalDatabase.threads.setRead(threadId)
      val intent = ConversationIntents.createBuilder(harness.context, from, threadId).blockingGet().build()
      val original = allOf(withId(R.id.conversation_item_body), withText("Buenos días."))
      val translation = allOf<View>(withId(R.id.conversation_item_translation), hasSibling(original))
      ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        openConversation(scenario, intent)
        scrollToDescendant(R.id.conversation_item_recycler, original, timeoutMs = 20_000)
        onView(translation).check(matches(withEffectiveVisibility(Visibility.GONE)))
      }

      enableDirectionThroughSettings(from, TranslationDirection("es", "en"))
      ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        openConversation(scenario, intent)
        scrollToDescendant(R.id.conversation_item_recycler, original, timeoutMs = 20_000)
        waitUntil("The first message did not establish the live session", 30_000) {
          var translated = false
          onView(translation).check { view, _ ->
            translated = allOf(isDisplayed(), withText(containsString("Good morning"))).matches(view)
          }
          translated
        }

        lateinit var rows: InlineTranslationRows
        lateinit var session: InlineTranslationSession
        scenario.onActivity { activity ->
          val recycler = activity.findViewById<RecyclerView>(R.id.conversation_item_recycler)
          val adapter = (recycler.adapter as ConcatAdapter).adapters.filterIsInstance<ConversationAdapterV2>().single()
          rows = requireNotNull(adapter.inlineTranslationRows)
          session = requireNotNull(rows.testField("session").get(rows) as? InlineTranslationSession)
          // Hold only the acknowledgement locally. Identity verification, submission and the
          // successful callback still go through the two Android app processes.
          val providerField = session.testField("provider")
          val real = providerField.get(session) as ITranslationProvider
          providerField.set(session, object : ITranslationProvider by real {
            override fun submitTranslation(request: TranslationRequest): SubmitAck {
              val pending = requireNotNull(session.testField("pending").get(session))
              val result = pending.testField("result").get(pending) as CompletableDeferred<*>
              result.invokeOnCompletion { replyReceived.countDown() }
              val ack = real.submitTranslation(request)
              if (ack.statusCode == TranslationContract.STATUS_ACCEPTED) {
                accepted.countDown()
                try {
                  releaseAcknowledgement.await(5, TimeUnit.SECONDS)
                } finally {
                  acknowledgementReturned.countDown()
                }
              }
              return ack
            }
          })
        }

        messages += insert(from, threadId, now, "Buenos días.")
        SignalDatabase.messages.deleteMessage(primer)
        messages.remove(primer)
        assertTrue("The real provider must accept the request", accepted.await(15, TimeUnit.SECONDS))
        assertTrue("The real callback did not arrive before the acknowledgement", replyReceived.await(2, TimeUnit.SECONDS))
        scenario.onActivity {
          assertSame("The submission must still be active", session, rows.testField("session").get(rows))
          val pending = requireNotNull(session.testField("pending").get(session))
          val result = pending.testField("result").get(pending) as CompletableDeferred<*>
          assertTrue("The held reply must contain a successful translation", (result.getCompleted() as? String)?.contains("Good morning") == true)
          assertEquals(1L, acknowledgementReturned.count)
          preferences.write(null)
          assertNull(rows.testField("session").get(rows))
          releaseAcknowledgement.countDown()
        }
        assertTrue(acknowledgementReturned.await(5, TimeUnit.SECONDS))
        waitUntil("The retired submission did not finish", 5_000) { session.testField("pending").get(session) == null }
        scrollToDescendant(R.id.conversation_item_recycler, original, timeoutMs = 20_000)
        onView(translation).check(matches(withEffectiveVisibility(Visibility.GONE)))
        onView(original).check(matches(isDisplayed()))
      }
    } finally {
      releaseAcknowledgement.countDown()
      instrumentation.runOnMainSync { preferences.write(null) }
      messages.forEach { SignalDatabase.messages.deleteMessage(it) }
    }
  }

  private fun Any.testField(name: String) = javaClass.getDeclaredField(name).apply { isAccessible = true }

  @Test
  fun unavailableOrWrongSignerProviderCannotBeBound() {
    val fixture = InstrumentationRegistry.getArguments().getString("collieglotIdentityFixture")
    assumeTrue("Set collieglotIdentityFixture to absent or wrong-signer", fixture != null)
    assertTrue("Use the pinned TrailBlazer APK", CollieglotIdentity.configured)
    assertTrue("Unknown provider fixture: $fixture", fixture == "absent" || fixture == "wrong-signer")

    val context = harness.context
    val info = try {
      context.packageManager.getPackageInfo(CollieglotIdentity.PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES)
    } catch (_: PackageManager.NameNotFoundException) {
      null
    }
    assertEquals("Fixture must have the expected package installation state", fixture == "wrong-signer", info != null)
    if (info != null) {
      val signer = requireNotNull(info.signingInfo?.apkContentsSigners?.singleOrNull())
      val actual = Hex.toStringCondensed(MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()))
      assertFalse("Fixture must have a different current signer", actual == BuildConfig.COLLIEGLOT_SIGNER_SHA256)
    }

    val identity = CollieglotIdentity(context)
    assertNull(identity.service())
    assertNull(identity.onboardingIntent())
  }

  @Test
  fun approvedProviderTranslatesASyntheticSentenceOverBinder() = runBlocking(Dispatchers.Main) {
    assumeTrue("Run against the explicitly pinned development artifacts", CollieglotIdentity.configured)
    val context = harness.context
    val endpoint = requireNotNull(CollieglotIdentity(context).service()) { "Install the pinned Collieglot APK" }
    val completion = CompletableDeferred<Pair<Int, TranslationResult>>()
    val callback = object : ITranslationCallback.Stub() {
      override fun onTranslationResult(result: TranslationResult?) {
        if (result != null) completion.complete(Binder.getCallingUid() to result)
      }

      override fun onCapabilitiesChanged(event: CapabilityChangeEvent?) = Unit
    }

    CollieglotBinding(context, endpoint).use { binding ->
      val remote = requireNotNull(binding.open()) { "The pinned service did not bind" }
      val snapshot = requireNotNull(TranslationRpc.call { remote.getCapabilities(InlineTranslationCapabilities.VERSION) })
      assertEquals("Capability status", TranslationContract.STATUS_OK, snapshot.statusCode)
      val capabilities = requireNotNull(InlineTranslationCapabilities.parse(snapshot))
      assertTrue("Install the approved Spanish-to-English pack before running this test", TranslationDirection("es", "en") in capabilities.readyDirections)
      val session = requireNotNull(TranslationRpc.call { remote.openSession(callback, InlineTranslationCapabilities.VERSION) }) {
        "The provider did not return a session reply"
      }
      assertEquals("Open-session status", TranslationContract.STATUS_OK, session.statusCode)
      val token = requireNotNull(session.sessionToken)
      val requestId = UUID.randomUUID().toString()
      val request = TranslationRequest().apply {
        sessionToken = token
        requestToken = requestId
        detectionMode = TranslationContract.DETECTION_FIXED_SOURCE
        sourceTag = "es"
        targetTag = "en"
        text = "Buenos días."
      }
      try {
        val ack = requireNotNull(TranslationRpc.call { remote.submitTranslation(request) }) { "The provider did not return an acknowledgement" }
        assertEquals("Submission status", TranslationContract.STATUS_ACCEPTED, ack.statusCode)
        val (senderUid, result) = withTimeout(35_000L) { completion.await() }
        assertEquals("Callback sender UID", endpoint.uid, senderUid)
        assertTrue("The terminal reply must match this request and session", capabilities.isReplyTo(result, token, requestId))
        assertEquals("Terminal status", TranslationContract.STATUS_OK, result.statusCode)
        assertTrue("The provider must translate the synthetic sentence", result.translatedText?.contains("Good morning") == true)
      } finally {
        TranslationRpc.finish { remote.closeSession(token) }
      }
    }
  }

  @Test
  fun approvedProviderReportsTheInstalledRoutesAfterRemoval() {
    val fixture = InstrumentationRegistry.getArguments().getString("collieglotPackFixture")
    assumeTrue("Set collieglotPackFixture to removed, chinese-removed, german-pair, or empty", fixture != null)
    val removed = if (fixture == "chinese-removed") TranslationDirection("en", "zh-Hant") else TranslationDirection("es", "en")
    val germanPair = setOf(TranslationDirection("en", "de"), TranslationDirection("de", "en"))
    val remaining = when (fixture) {
      "removed" -> null
      "chinese-removed" -> germanPair + TranslationDirection("es", "en")
      "german-pair" -> germanPair
      "empty" -> emptySet()
      else -> error("Unknown pack fixture $fixture")
    }
    val context = harness.context
    val endpoint = requireNotNull(CollieglotIdentity(context).service()) { "Install the pinned Collieglot APK" }
    val capabilities = runBlocking(Dispatchers.Main) {
      CollieglotBinding(context, endpoint).use { binding ->
        val remote = requireNotNull(binding.open())
        val caps = requireNotNull(TranslationRpc.call { remote.getCapabilities(InlineTranslationCapabilities.VERSION) })
        requireNotNull(InlineTranslationCapabilities.parse(caps)) { "Approve TrailBlazer first" }
      }
    }

    assertFalse(removed in capabilities.readyDirections)
    if (remaining != null) assertEquals(remaining, capabilities.readyDirections)

    val recipient = harness.others.single()
    val preferences = InlineTranslationPreferences(context, recipient)
    val previous = preferences.read()
    val intent = ConversationSettingsActivity.forRecipient(context, Recipient.resolved(recipient))
    val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    try {
      preferences.write(removed)
      ActivityScenario.launch<ConversationSettingsActivity>(intent).use {
        checkNotNull(device.wait(Until.findObject(By.text(context.getString(R.string.InlineTranslation__title))), 15_000L)).click()
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.InlineTranslation__selected_unavailable))), 15_000L))
        if (fixture == "empty") {
          assertTrue(device.hasObject(By.text(context.getString(R.string.InlineTranslation__no_directions))))
        }
      }
      assertEquals(removed, preferences.read())
    } finally {
      preferences.write(previous)
    }
  }

  private fun enableDirectionThroughSettings(from: RecipientId, pair: TranslationDirection) {
    val context = harness.context
    val intent = ConversationSettingsActivity.forRecipient(context, Recipient.resolved(from))
    val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    val locale = context.resources.configuration.locales[0]
    val source = Locale.forLanguageTag(pair.source).getDisplayName(locale)
    val target = Locale.forLanguageTag(pair.target).getDisplayName(locale)
    val direction = By.text("$source → $target")
    ActivityScenario.launch<ConversationSettingsActivity>(intent).use {
      checkNotNull(device.wait(Until.findObject(By.text(context.getString(R.string.InlineTranslation__title))), 15_000L)) {
        "The beta conversation settings did not expose incoming translation"
      }.click()

      val ready = device.wait(Until.findObject(direction), 5_000L)
      if (ready != null) {
        ready.click()
      } else {
        checkNotNull(device.wait(Until.findObject(By.text(context.getString(R.string.InlineTranslation__set_up))), 10_000L)) {
          "The approved provider could not be opened for pairing"
        }.click()
        val allowAccess = By.pkg(CollieglotIdentity.PACKAGE).text(Pattern.compile("Allow access", Pattern.CASE_INSENSITIVE))
        checkNotNull(device.wait(Until.findObject(allowAccess), 10_000L)) {
          "Collieglot did not display the approval prompt. Install the fixture’s model before running."
        }.click()
        checkNotNull(device.wait(Until.findObject(direction), 15_000L)) {
          "Collieglot did not expose ${pair.source} to ${pair.target} after pairing"
        }.click()
      }
    }
  }

  private data class RouteFixture(val direction: TranslationDirection, val original: String, val expected: String)

  private fun routeFixture(): RouteFixture = when (val name = InstrumentationRegistry.getArguments().getString("collieglotDirectionFixture", "es-en")) {
    "es-en" -> RouteFixture(TranslationDirection("es", "en"), "Buenos días.", "Good morning")
    "en-de" -> RouteFixture(TranslationDirection("en", "de"), "Good morning.", "Guten Morgen")
    "de-en" -> RouteFixture(TranslationDirection("de", "en"), "Guten Morgen.", "Good morning")
    "en-zh-Hant" -> RouteFixture(TranslationDirection("en", "zh-Hant"), "The book is in the library.", "圖書館")
    else -> error("Unknown direction fixture $name")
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
