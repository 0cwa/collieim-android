/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messagedetails

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.ScreenLockController
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.MessageType
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.MessageId
import org.thoughtcrime.securesms.database.model.MessageSourceKind
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.main.MainDetailRoute
import org.thoughtcrime.securesms.main.MainNavigationEvents
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.profiles.ProfileName
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.DisableAnimationsRule
import org.thoughtcrime.securesms.testing.SignalActivityRule
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Deterministic API 35 instrumentation test and screenshot proof for verified Sending device ID
 * rendering in Message Details (primary device, linked device, and hidden for unknown/local rows).
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 35, maxSdkVersion = 35)
class MessageSourceProvenanceScreenshotTest {

  @get:Rule(order = 0)
  val animations = DisableAnimationsRule()

  @get:Rule(order = 1)
  val harness = SignalActivityRule(othersCount = 1, networkEnabled = false)

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context: Context get() = harness.context

  @Test
  fun messageDetailsDisplaysVerifiedSendingDeviceAndHidesUnknown() {
    val authorId = harness.others.single()
    SignalDatabase.recipients.setProfileName(authorId, ProfileName.fromParts("Alex", ""))
    val author = Recipient.resolved(authorId)
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(author)

    val previousScreenSecurity = SignalStore.settings.isScreenSecurityEnabled
    val previousAutoLock = ScreenLockController.autoLock
    val previousLockAtStart = ScreenLockController.lockScreenAtStart
    val insertedIds = mutableListOf<Long>()

    try {
      SignalStore.settings.isScreenSecurityEnabled = false
      ScreenLockController.enableAutoLock(false)
      ScreenLockController.lockScreenAtStart = false

      val baseTime = System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(10)

      val primaryId = SignalDatabase.messages.insertMessageInbox(
        IncomingMessage(
          type = MessageType.NORMAL,
          from = authorId,
          sentTimeMillis = baseTime,
          serverTimeMillis = baseTime,
          receivedTimeMillis = baseTime + 2_000L,
          body = "Verified message from primary phone",
          sourceKind = MessageSourceKind.INCOMING_CIPHER,
          sourceDeviceId = 1
        ),
        threadId
      ).get().messageId
      insertedIds += primaryId

      val linkedId = SignalDatabase.messages.insertMessageInbox(
        IncomingMessage(
          type = MessageType.NORMAL,
          from = authorId,
          sentTimeMillis = baseTime + 60_000L,
          serverTimeMillis = baseTime + 60_000L,
          receivedTimeMillis = baseTime + 62_000L,
          body = "Verified message from linked desktop",
          sourceKind = MessageSourceKind.INCOMING_CIPHER,
          sourceDeviceId = 3
        ),
        threadId
      ).get().messageId
      insertedIds += linkedId

      val unverifiedId = SignalDatabase.messages.insertMessageOutbox(
        OutgoingMessage.text(
          threadRecipient = author,
          body = "Locally sent message without verified source",
          expiresIn = 0,
          sentTimeMillis = baseTime + 120_000L
        ),
        threadId
      ).messageId
      insertedIds += unverifiedId
      SignalDatabase.messages.markAsSent(unverifiedId, true)

      val unverifiedRecord = MessageTable.withAttachmentData(SignalDatabase.messages.getMessageRecord(unverifiedId))
      assertEquals(MessageSourceKind.UNKNOWN, unverifiedRecord.sourceKind)
      assertNull(unverifiedRecord.sourceDeviceId)
      assertNull(unverifiedRecord.verifiedSourceDeviceId)
      assertEquals(1, unverifiedRecord.fromDeviceId)

      val label = context.getString(R.string.MessageDetailsHeader__sending_device_id)
      val expectedPrimary = "$label ${context.getString(R.string.MessageDetailsHeader__sending_device_primary, 1)}"
      val expectedLinked = "$label ${context.getString(R.string.MessageDetailsHeader__sending_device_linked, 3)}"
      val expectedCopyDescription = context.getString(R.string.MessageDetailsHeader__copy_sending_device_id)

      // 1. Verified primary device (source_kind = INCOMING_CIPHER, source_device_id = 1)
      openMessageDetails(authorId, primaryId) { scenario ->
        awaitHeader(scenario) { activity ->
          val text = activity.findViewById<TextView>(R.id.message_details_header_sending_device)
          text != null && text.visibility == View.VISIBLE && text.text.toString() == expectedPrimary
        }

        scenario.onActivity { activity ->
          val container = activity.findViewById<View>(R.id.message_details_header_sending_device_container)
          val text = activity.findViewById<TextView>(R.id.message_details_header_sending_device)
          val copy = activity.findViewById<ImageButton>(R.id.message_details_header_sending_device_copy)
          assertEquals(View.VISIBLE, container.visibility)
          assertEquals(View.VISIBLE, text.visibility)
          assertEquals(View.VISIBLE, copy.visibility)
          assertEquals(expectedPrimary, text.text.toString())
          assertEquals(expectedCopyDescription, copy.contentDescription?.toString())
          assertOnlyLabelItalicized(text.text as Spanned, label)
        }

        capture(scenario, "01-message-details-primary-device.png")
      }

      // 2. Verified linked device (source_kind = INCOMING_CIPHER, source_device_id = 3)
      openMessageDetails(authorId, linkedId) { scenario ->
        awaitHeader(scenario) { activity ->
          val text = activity.findViewById<TextView>(R.id.message_details_header_sending_device)
          text != null && text.visibility == View.VISIBLE && text.text.toString() == expectedLinked
        }

        scenario.onActivity { activity ->
          val container = activity.findViewById<View>(R.id.message_details_header_sending_device_container)
          val text = activity.findViewById<TextView>(R.id.message_details_header_sending_device)
          val copy = activity.findViewById<ImageButton>(R.id.message_details_header_sending_device_copy)
          assertEquals(View.VISIBLE, container.visibility)
          assertEquals(View.VISIBLE, text.visibility)
          assertEquals(View.VISIBLE, copy.visibility)
          assertEquals(expectedLinked, text.text.toString())
          assertEquals(expectedCopyDescription, copy.contentDescription?.toString())
          assertOnlyLabelItalicized(text.text as Spanned, label)
        }

        capture(scenario, "02-message-details-linked-device.png")
      }

      // 3. Unverified locally-sent message (source_kind = UNKNOWN, source_device_id = null, from_device_id = 1)
      openMessageDetails(authorId, unverifiedId) { scenario ->
        awaitHeader(scenario) { activity ->
          val transport = activity.findViewById<TextView>(R.id.message_details_header_transport)
          val sentTime = activity.findViewById<TextView>(R.id.message_details_header_sent_time)
          transport != null && transport.text.isNotEmpty() && sentTime != null && sentTime.text.isNotEmpty()
        }

        scenario.onActivity { activity ->
          val container = activity.findViewById<View>(R.id.message_details_header_sending_device_container)
          val text = activity.findViewById<TextView>(R.id.message_details_header_sending_device)
          val copy = activity.findViewById<ImageButton>(R.id.message_details_header_sending_device_copy)
          assertEquals(View.GONE, container.visibility)
          assertEquals(View.GONE, text.visibility)
          assertEquals(View.GONE, copy.visibility)
        }

        capture(scenario, "03-message-details-unknown-hidden.png")
      }

      // 4. Verify copy button writes raw numeric device IDs after screenshots are captured
      //    so the Android 15 system clipboard overlay never appears in retained screenshots.
      openMessageDetails(authorId, primaryId) { scenario ->
        awaitHeader(scenario) { activity ->
          val text = activity.findViewById<TextView>(R.id.message_details_header_sending_device)
          text != null && text.visibility == View.VISIBLE && text.text.toString() == expectedPrimary
        }
        assertCopyCopiesNumericId(scenario, expectedRawId = "1")
      }

      openMessageDetails(authorId, linkedId) { scenario ->
        awaitHeader(scenario) { activity ->
          val text = activity.findViewById<TextView>(R.id.message_details_header_sending_device)
          text != null && text.visibility == View.VISIBLE && text.text.toString() == expectedLinked
        }
        assertCopyCopiesNumericId(scenario, expectedRawId = "3")
      }
    } finally {
      restoreEverySetting(
        { insertedIds.asReversed().forEach { SignalDatabase.messages.deleteMessage(it) } },
        { SignalStore.settings.isScreenSecurityEnabled = previousScreenSecurity },
        { ScreenLockController.enableAutoLock(previousAutoLock) },
        { ScreenLockController.lockScreenAtStart = previousLockAtStart }
      )
    }
  }

  private fun openMessageDetails(
    recipientId: org.signal.core.models.recipients.RecipientId,
    messageId: Long,
    block: (ActivityScenario<MainActivity>) -> Unit
  ) {
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      scenario.onActivity { activity ->
        activity.onEvent(
          MainNavigationEvents.GoToDetail(
            MainDetailRoute.Chats.MessageDetails(recipientId, MessageId(messageId))
          )
        )
      }
      block(scenario)
    }
  }

  private fun awaitHeader(
    scenario: ActivityScenario<MainActivity>,
    timeoutMs: Long = 15_000L,
    predicate: (MainActivity) -> Boolean
  ) {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (System.nanoTime() < deadline) {
      var matched = false
      scenario.onActivity { activity ->
        matched = predicate(activity)
      }
      if (matched) {
        return
      }
      Thread.sleep(100)
    }
    throw AssertionError("Timed out waiting for MessageDetailsFragment header state")
  }

  private fun assertOnlyLabelItalicized(spanned: Spanned, label: String) {
    val italicSpans = spanned.getSpans(0, spanned.length, StyleSpan::class.java)
      .filter { (it.style and Typeface.ITALIC) != 0 }

    assertTrue("Expected italic span on Collie Sending device ID label", italicSpans.isNotEmpty())
    italicSpans.forEach { span ->
      assertEquals(0, spanned.getSpanStart(span))
      assertEquals(label.length, spanned.getSpanEnd(span))
    }
  }

  private fun assertCopyCopiesNumericId(scenario: ActivityScenario<MainActivity>, expectedRawId: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    scenario.onActivity { activity ->
      clipboard.setPrimaryClip(ClipData.newPlainText("seed", "cleared"))
      val copy = activity.findViewById<ImageButton>(R.id.message_details_header_sending_device_copy)
      assertTrue(copy.performClick())
    }
    val clip = clipboard.primaryClip
    assertNotNull(clip)
    assertEquals(expectedRawId, clip!!.getItemAt(0).text.toString())
  }

  private fun <T : Activity> capture(scenario: ActivityScenario<T>, name: String) {
    instrumentation.waitForIdleSync()

    val windowDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (System.nanoTime() < windowDeadline) {
      if (instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == context.packageName) {
        break
      }
      Thread.sleep(100)
    }

    val frameCommitted = CountDownLatch(1)
    scenario.onActivity { activity ->
      assertEquals(
        "Screen security must be disabled during evidence capture",
        0,
        activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE
      )
      val view = activity.window.decorView
      assertTrue("Evidence capture requires an attached hardware-rendered window", view.isAttachedToWindow && view.isHardwareAccelerated)
      view.viewTreeObserver.registerFrameCommitCallback { frameCommitted.countDown() }
      view.invalidate()
    }
    assertTrue("Rendered frame must commit before capture", frameCommitted.await(5, TimeUnit.SECONDS))

    val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot()) { "Could not capture $name" }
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
        val directory = File(parent, OUTPUT_SUBDIR)
        assertTrue(directory.isDirectory || directory.mkdirs())
        File(directory, name).outputStream().use { output ->
          assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
      }
    } finally {
      screenshot.recycle()
    }
  }

  private fun restoreEverySetting(vararg operations: () -> Unit) {
    var failure: Throwable? = null
    for (operation in operations) {
      try {
        operation()
      } catch (error: Throwable) {
        if (failure == null) failure = error else failure.addSuppressed(error)
      }
    }
    failure?.let { throw it }
  }

  companion object {
    private const val OUTPUT_SUBDIR = "message-source-provenance"
  }
}
