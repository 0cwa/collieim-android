/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.view.children
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.longClick
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.storage.keyvalue.PlainTextKeyValueStore
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.ScreenLockController
import org.thoughtcrime.securesms.components.InputPanel
import org.thoughtcrime.securesms.components.menu.SignalBottomActionBar
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.conversationlist.ConversationListItem
import org.thoughtcrime.securesms.database.DraftTable
import org.thoughtcrime.securesms.database.SendCancellation
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.jobs.IndividualSendJobV2
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.mms.QuoteId
import org.thoughtcrime.securesms.mms.QuoteMissingState
import org.thoughtcrime.securesms.mms.QuoteModel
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
    val replacement = "Meet at the main entrance."
    val latest = "The train leaves at noon."
    val reply = QuoteModel(base + 4, Recipient.self().id, latest, QuoteMissingState.None, null, null, QuoteModel.Type.NORMAL, null)
    fun insert(body: String, offset: Long, target: Long = 0, quote: QuoteModel? = null): Long {
      val message = OutgoingMessage(recipient = recipient, body = body, timestamp = base + offset, isSecure = true, messageToEdit = target, quote = quote)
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
    val device = UiDevice.getInstance(instrumentation)
    val cancelAction = By.text("Cancel sending")
    fun select(body: String) {
      show(body)
      onView(withText(body)).perform(longClick())
      onView(withId(R.id.conversation_bottom_action_bar)).check(matches(isDisplayed())).check { view, _ ->
        // The bar owns all actions, including those moved into More on narrow screens.
        val actions = (view as SignalBottomActionBar).items
        assertEquals(if (CollieFlags.cancelSending) 1 else 0, actions.count { it.title == "Cancel sending" })
      }
      device.waitForIdle()
    }
    fun chooseAction(body: String, title: String, name: String? = null) {
      select(body)
      val action = By.text(title)
      if (!device.hasObject(action)) {
        onView(withText(R.string.SignalBottomActionBar_more)).perform(click())
      }
      assertTrue(device.wait(Until.hasObject(action), 10_000))
      if (name != null) capture(name)
      checkNotNull(device.findObject(action)).click()
    }
    fun savedReply(): Boolean {
      val drafts = SignalDatabase.drafts.getDrafts(thread)
      return drafts.getDraftOfType(DraftTable.Draft.TEXT)?.value == replacement &&
        drafts.getDraftOfType(DraftTable.Draft.QUOTE)?.value == QuoteId(reply.id, reply.author).serialize() &&
        drafts.getDraftOfType(DraftTable.Draft.MESSAGE_EDIT) == null
    }
    fun assertDraft() {
      onView(withId(R.id.conversation_item_recycler)).check(matches(isDisplayed()))
      assertTrue(device.wait(Until.hasObject(By.text(replacement)), 20_000))
      onView(withId(R.id.embedded_text_editor)).check(matches(withText(replacement)))
      onView(withId(R.id.conversation_input_panel)).check { view, _ ->
        val panel = view as InputPanel
        assertFalse(panel.inEditMessageMode())
        assertEquals(reply.id, panel.quote.get().id)
        assertEquals(reply.author, panel.quote.get().author)
      }
      compose.waitUntil(20_000) { savedReply() }
      assertTrue(manager.findMinimalJobs { it.factoryKey == IndividualSendJobV2.KEY }.isEmpty())
    }
    fun cancel(body: String, name: String, id: Long) {
      chooseAction(body, "Cancel sending", name)
      compose.waitUntil(20_000) { SignalDatabase.messages.getMessageRecordOrNull(id) == null }
    }

    open().use {
      show(pending)
      capture("pending")
      if (!CollieFlags.cancelSending) {
        select(pending)
        assertFalse(device.hasObject(cancelAction))
        capture("stable-menu")
        if (device.hasObject(By.text("More"))) {
          onView(withText(R.string.SignalBottomActionBar_more)).perform(click())
          assertTrue(device.wait(Until.hasObject(By.text("Delete")), 10_000))
          assertFalse(device.hasObject(cancelAction))
          capture("stable-more")
          device.pressBack()
        }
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
      val latestId = insert(latest, 4, confirmed)
      val lateJob = IndividualSendJobV2(latestId, recipient, false, false)
      manager.add(lateJob)
      val lateIds = listOf(lateJob.id)
      compose.waitUntil(20_000) { manager.getJobSpecs(lateIds).isNotEmpty() }
      assertTrue(SendCancellation.beginDispatch(latestId))
      chooseAction(latest, "Cancel sending")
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

      val beingEdited = "Meet by the ticket office."
      val originalId = insert(beingEdited, 5, quote = reply)
      manager.add(IndividualSendJobV2(originalId, recipient, false, false))
      chooseAction(beingEdited, "Edit")
      val editor = By.res(harness.context.packageName, "embedded_text_editor")
      assertTrue(device.wait(Until.hasObject(editor.text(beingEdited)), 20_000))
      onView(withId(R.id.embedded_text_editor)).perform(replaceText(replacement), closeSoftKeyboard())
      cancel(beingEdited, "draft-menu", originalId)
      assertDraft()
      capture("draft")
    }
    assertTrue("The reply draft survived activity teardown", savedReply())
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      // Use the row for this exact thread. Replaying a launch intent can leave the list on screen.
      var opened = false
      compose.waitUntil(20_000) {
        scenario.onActivity { activity ->
          val list = activity.findViewById<RecyclerView>(R.id.list)
          val row = list?.children?.filterIsInstance<ConversationListItem>()?.firstOrNull { it.threadId == thread && it.isShown }
          opened = row?.performClick() == true
        }
        opened
      }
      show(latest)
      assertDraft()
      capture("draft-reopened")
    }
  }

  private fun capture(name: String) {
    instrumentation.waitForIdleSync()
    instrumentation.uiAutomation.waitForIdle(500, 5_000)
    if (name == "edit-menu" || name == "draft") {
      val control = if (name == "edit-menu") R.id.conversation_bottom_action_bar else R.id.embedded_text_editor
      onView(withId(control)).check { view, _ ->
        val notice = view.rootView.findViewById<View>(com.google.android.material.R.id.snackbar_text)?.parent as? View
        val bounds = Rect()
        if (notice?.getGlobalVisibleRect(bounds) == true) {
          val controlBounds = Rect()
          assertTrue(view.getGlobalVisibleRect(controlBounds))
          assertFalse("Cancellation notice obscures $name", Rect.intersects(bounds, controlBounds))
        }
      }
    }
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
