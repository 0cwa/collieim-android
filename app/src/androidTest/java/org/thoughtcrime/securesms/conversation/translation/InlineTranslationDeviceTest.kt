/*
 * Copyright 2026 0cwa
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.translation

import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.containsString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import org.thoughtcrime.securesms.database.MessageType
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.SignalActivityRule
import org.thoughtcrime.securesms.testing.actions.scrollToDescendant
import java.security.MessageDigest
import java.util.Locale

/** API 35 tests for the pinned development APKs and their supported provider states. */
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

        enableSpanishThroughSettings(from)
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
  fun approvedProviderStopsAdvertisingSpanishWhenThePackIsMissing() {
    val fixture = InstrumentationRegistry.getArguments().getString("collieglotPackFixture")
    assumeTrue("Set collieglotPackFixture to removed", fixture != null)
    assertTrue("Unknown pack fixture: $fixture", fixture == "removed")
    val context = harness.context
    val endpoint = requireNotNull(CollieglotIdentity(context).service()) { "Install the pinned Collieglot APK" }
    val capabilities = runBlocking(Dispatchers.Main) {
      CollieglotBinding(context, endpoint).use { binding ->
        val remote = requireNotNull(binding.open())
        val caps = requireNotNull(TranslationRpc.call { remote.getCapabilities(InlineTranslationCapabilities.VERSION) })
        requireNotNull(InlineTranslationCapabilities.parse(caps)) { "Approve TrailBlazer first" }
      }
    }

    assertFalse(TranslationDirection("es", "en") in capabilities.readyDirections)
  }

  private fun enableSpanishThroughSettings(from: RecipientId) {
    val context = harness.context
    val intent = ConversationSettingsActivity.forRecipient(context, Recipient.resolved(from))
    val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    val locale = context.resources.configuration.locales[0]
    val spanish = Locale.forLanguageTag("es").getDisplayName(locale)
    val english = Locale.forLanguageTag("en").getDisplayName(locale)
    val direction = By.text("$spanish → $english")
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
        checkNotNull(device.wait(Until.findObject(By.pkg(CollieglotIdentity.PACKAGE).text("Allow access")), 10_000L)) {
          "Collieglot did not recognize the signed TrailBlazer caller"
        }.click()
        checkNotNull(device.wait(Until.findObject(direction), 15_000L)) {
          "Collieglot did not expose the verified Spanish to English pack after pairing"
        }.click()
      }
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
