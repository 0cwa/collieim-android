/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.longClick
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isPlatformPopup
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.storage.keyvalue.PlainTextKeyValueStore
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.ScreenLockController
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.database.SendCancellation
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.jobs.IndividualSendJobV2
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.DisableAnimationsRule
import org.thoughtcrime.securesms.testing.SignalActivityRule
import org.thoughtcrime.securesms.testing.actions.scrollToDescendant

/** The instrumentation application holds the real job queue without starting workers. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 35)
class CancelSendingDeviceTest {
  @get:Rule val harness = SignalActivityRule(othersCount = 1, networkEnabled = false)
  @get:Rule val animations = DisableAnimationsRule()
  @get:Rule val compose = createEmptyComposeRule()

  private val instrumentation = InstrumentationRegistry.getInstrumentation()

  @Test
  fun pendingMessageAndEdit() {
    val security = SignalStore.settings.isScreenSecurityEnabled
    val biometric = PlainTextKeyValueStore.biometricScreenLockEnabled
    val autoLock = ScreenLockController.autoLock
    val lockAtStart = ScreenLockController.lockScreenAtStart
    try {
      SignalStore.settings.isScreenSecurityEnabled = false
      PlainTextKeyValueStore.biometricScreenLockEnabled = false
      ScreenLockController.enableAutoLock(false)
      ScreenLockController.lockScreenAtStart = false
      exerciseConversation()
    } finally {
      SignalStore.settings.isScreenSecurityEnabled = security
      PlainTextKeyValueStore.biometricScreenLockEnabled = biometric
      ScreenLockController.enableAutoLock(autoLock)
      ScreenLockController.lockScreenAtStart = lockAtStart
    }
  }

  private fun exerciseConversation() {
    val recipient = Recipient.resolved(harness.others.single())
    val thread = SignalDatabase.threads.getOrCreateThreadIdFor(recipient)
    val base = System.currentTimeMillis() - 10_000
    val original = "The train leaves at ten."
    val edit = "The train leaves at eleven."
    val pending = "I will bring the tickets."
    fun insert(body: String, offset: Long, target: Long = 0): Long {
      val message = OutgoingMessage(recipient = recipient, body = body, timestamp = base + offset, isSecure = true, messageToEdit = target)
      return SignalDatabase.messages.insertMessageOutbox(message, thread).messageId
    }
    val confirmed = insert(original, 1)
    SignalDatabase.messages.markAsSent(confirmed)
    val editId = insert(edit, 2, confirmed)
    val pendingId = insert(pending, 3)
    val manager = AppDependencies.jobManager
    val jobs = listOf(editId, pendingId).map { IndividualSendJobV2(it, recipient, false, false) }
    jobs.forEach { manager.add(it) }
    val ids = jobs.map { it.id }
    compose.waitUntil(20_000) { manager.getJobSpecs(ids).size == 2 }
    val intent = ConversationIntents.createBuilder(harness.context, recipient.id, thread).blockingGet().build()

    fun open() = ActivityScenario.launch(MainActivity::class.java).onActivity {
      val launcher = it.intent
      instrumentation.callActivityOnNewIntent(it, Intent(intent))
      it.intent = launcher
    }
    fun show(body: String) {
      scrollToDescendant(R.id.conversation_item_recycler, withText(body), timeoutMs = 20_000)
      compose.waitForIdle()
    }
    fun menu(body: String) {
      show(body)
      onView(withText(body)).perform(longClick())
      compose.waitForIdle()
      onView(withId(R.id.signal_context_menu_list)).inRoot(isPlatformPopup()).check(matches(isDisplayed()))
    }
    fun cancel(body: String, name: String, id: Long) {
      menu(body)
      val action = onView(withText("Cancel sending")).inRoot(isPlatformPopup())
      action.check(matches(isDisplayed()))
      capture(name)
      action.perform(click())
      compose.waitUntil(20_000) { SignalDatabase.messages.getMessageRecordOrNull(id) == null }
    }

    open().use {
      show(pending)
      capture("pending")
      if (!CollieFlags.cancelSending) {
        menu(pending)
        onView(withText("Cancel sending")).inRoot(isPlatformPopup()).check(doesNotExist())
        capture("stable-menu")
        assertEquals(2, manager.getJobSpecs(ids).size)
        return
      }
      cancel(pending, "message-menu", pendingId)
      compose.waitUntil(20_000) { manager.getJobSpecs(ids).singleOrNull()?.id == ids.first() }
      cancel(edit, "edit-menu", editId)
      show(original)
      compose.waitUntil(20_000) { manager.getJobSpecs(ids).isEmpty() }
      capture("restored")
    }
    open().use {
      show(original)
      onView(withText(edit)).check(doesNotExist())
      onView(withText(pending)).check(doesNotExist())
      assertTrue(SignalDatabase.messages.getMessageRecord(confirmed).isSent)
      assertNull(SignalDatabase.messages.getMessageRecordOrNull(editId))
      assertNull(SignalDatabase.messages.getMessageRecordOrNull(pendingId))
      assertTrue(manager.getJobSpecs(ids).isEmpty())
      capture("reopened")

      // Simulate the transport boundaries without making a network request.
      val latest = "The train leaves at noon."
      val latestId = insert(latest, 4, confirmed)
      val lateJob = IndividualSendJobV2(latestId, recipient, false, false)
      manager.add(lateJob)
      val lateIds = listOf(lateJob.id)
      compose.waitUntil(20_000) { manager.getJobSpecs(lateIds).isNotEmpty() }
      assertTrue(SendCancellation.beginDispatch(latestId))
      menu(latest)
      onView(withText("Cancel sending")).inRoot(isPlatformPopup()).perform(click())
      val device = UiDevice.getInstance(instrumentation)
      assertTrue(device.wait(Until.hasObject(By.text("Further attempts stopped. Server receipt is unknown.")), 20_000))
      assertTrue(SendCancellation.stopped(latestId))
      assertTrue(SignalDatabase.messages.getMessageRecord(latestId).isFailed)
      assertTrue(manager.getJobSpecs(lateIds).isEmpty())
      capture("uncertain")
      SendCancellation.accepted(latestId)
      SignalDatabase.messages.markAsSent(latestId)
      assertTrue(device.wait(Until.hasObject(By.text("The server received the edit before it could be canceled.")), 20_000))
      capture("late-edit")
      onView(withId(android.R.id.button1)).perform(click())
      show(latest)
    }
  }

  private fun capture(name: String) {
    instrumentation.waitForIdleSync()
    instrumentation.uiAutomation.waitForIdle(500, 5_000)
    val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
    try {
      val resolver = harness.context.contentResolver
      val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.png")
        put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/cancel-sending/")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
      }))
      checkNotNull(resolver.openOutputStream(uri)).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
      resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    } finally {
      bitmap.recycle()
    }
  }
}
