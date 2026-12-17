/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.conversation

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.ScreenLockController
import org.thoughtcrime.securesms.database.MessageType
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.grouphub.GroupHub
import org.thoughtcrime.securesms.grouphub.GroupHubStore
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.profiles.ProfileName
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.DisableAnimationsRule
import org.thoughtcrime.securesms.testing.SignalActivityRule
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Verifies the consolidated Collie section in Conversation Settings on API 35 and captures
 * screenshots for Group, Individual, and blocked Individual states.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 35, maxSdkVersion = 35)
class CollieConversationSectionScreenshotTest {
  @get:Rule(order = 0)
  val animations = DisableAnimationsRule()

  @get:Rule(order = 1)
  val harness = SignalActivityRule(othersCount = 2, createGroup = true, networkEnabled = false)

  @get:Rule(order = 2)
  val compose = createEmptyComposeRule()

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context get() = harness.context

  @Test
  fun collieSectionShowsCountsAndRespectsBlockedGuard() {
    assumeTrue("Requires TrailBlazer Beta flags for full Collie section", CollieFlags.groupHubs && CollieFlags.textFilters && CollieFlags.eventRetention)

    val contact = Recipient.resolved(harness.others.first())
    val testGroup = requireNotNull(harness.group)
    val previousScreenSecurity = SignalStore.settings.isScreenSecurityEnabled
    val previousAutoLock = ScreenLockController.autoLock
    val previousLockAtStart = ScreenLockController.lockScreenAtStart
    val previousStarredEnabled = SignalStore.labs.starredMessages
    val previousHubs = SignalStore.misc.groupHubs
    val previousBlocked = contact.isBlocked
    val insertedMessageIds = mutableListOf<Long>()

    try {
      SignalStore.settings.isScreenSecurityEnabled = false
      ScreenLockController.enableAutoLock(false)
      ScreenLockController.lockScreenAtStart = false
      SignalStore.labs.starredMessages = true

      SignalDatabase.recipients.setProfileName(contact.id, ProfileName.fromParts("Alex", ""))
      SignalDatabase.recipients.setBlocked(contact.id, false, 0L)
      val groupState = SignalDatabase.groups.getGroup(testGroup.groupId).get().requireV2GroupProperties().decryptedGroup
      SignalDatabase.groups.update(testGroup.groupId, groupState.copy(title = "Weekend plans"), null)

      val accountId = checkNotNull(SignalStore.account.aci).toString()
      SignalStore.misc.groupHubs = null
      GroupHubStore(accountId).save(
        GroupHub(
          name = "Weekend hub",
          general = testGroup.groupId.toString(),
          subgroups = listOf("room-1", "room-2")
        ),
        isEditing = false
      )

      val now = System.currentTimeMillis()
      val groupThreadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(testGroup.recipientId))
      val groupMsg1 = insertMessage(contact.id, groupThreadId, now - 2_000L, "Trailhead meetup at 8")
      val groupMsg2 = insertMessage(contact.id, groupThreadId, now - 1_000L, "Bring rain shells")
      insertedMessageIds += listOf(groupMsg1, groupMsg2)
      SignalDatabase.messages.setStarred(setOf(groupMsg1, groupMsg2), true)

      val directThreadId = SignalDatabase.threads.getOrCreateThreadIdFor(contact)
      val directMsg1 = insertMessage(contact.id, directThreadId, now - 500L, "See you Saturday")
      insertedMessageIds += directMsg1
      SignalDatabase.messages.setStarred(directMsg1, true)

      val sectionTitle = context.getString(R.string.ConversationSettings__collie_section_title)
      val sectionFooter = context.getString(R.string.ConversationSettings__collie_section_footer)
      val starredTitle = context.getString(R.string.ConversationSettingsFragment__starred_messages)
      val textFiltersTitle = context.getString(R.string.TextFiltersDialog__title)
      val timerNoticesTitle = context.getString(R.string.TimerNoticeRetention__title)
      val groupHubTitle = context.getString(R.string.GroupHub__for_general)
      val linkedRoomsSubtitle = context.resources.getQuantityString(R.plurals.GroupHub__linked_rooms_subtitle, 2, 2)

      ActivityScenario.launch<ConversationSettingsActivity>(
        ConversationSettingsActivity.forGroup(context, testGroup.groupId)
      ).use { scenario ->
        scrollCollieSectionIntoView(loadedTitle = "Weekend plans", sectionTitle = sectionTitle, sectionFooter = sectionFooter)
        compose.waitUntil(15_000) {
          ensureCollieSectionVisible(sectionTitle, sectionFooter)
          isDisplayed(sectionTitle) &&
            isDisplayed(sectionFooter) &&
            compose.onAllNodes(hasText(starredTitle) and hasText("2")).fetchSemanticsNodes().isNotEmpty() &&
            compose.onAllNodes(hasText(groupHubTitle) and hasText(linkedRoomsSubtitle)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        compose.onNodeWithText(sectionTitle).assertIsDisplayed()
        compose.onNode(hasText(starredTitle) and hasText("2")).assertIsDisplayed()
        compose.onNode(hasText(groupHubTitle) and hasText(linkedRoomsSubtitle) and hasText("2")).assertIsDisplayed()
        compose.onNodeWithText(sectionFooter).assertIsDisplayed()
        capture(scenario, "01-group-collie-section.png")

        // Deleting a starred message must refresh the conversation-scoped starred count live.
        SignalDatabase.messages.deleteMessage(groupMsg1)
        compose.waitUntil(15_000) {
          compose.onAllNodes(hasText(starredTitle) and hasText("1")).fetchSemanticsNodes().isNotEmpty()
        }
      }

      ActivityScenario.launch<ConversationSettingsActivity>(
        ConversationSettingsActivity.forRecipient(context, Recipient.resolved(contact.id))
      ).use { scenario ->
        scrollCollieSectionIntoView(loadedTitle = "Alex", sectionTitle = sectionTitle, sectionFooter = sectionFooter)
        compose.waitUntil(15_000) {
          ensureCollieSectionVisible(sectionTitle, sectionFooter)
          isDisplayed(sectionTitle) &&
            isDisplayed(sectionFooter) &&
            compose.onAllNodes(hasText(starredTitle) and hasText("1")).fetchSemanticsNodes().isNotEmpty() &&
            compose.onAllNodesWithText(textFiltersTitle).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        compose.onNodeWithText(sectionTitle).assertIsDisplayed()
        compose.onNode(hasText(starredTitle) and hasText("1")).assertIsDisplayed()
        compose.onNodeWithText(textFiltersTitle).assertIsDisplayed()
        compose.onNodeWithText(timerNoticesTitle).assertIsDisplayed()
        compose.onNodeWithText(sectionFooter).assertIsDisplayed()
        capture(scenario, "02-individual-collie-section.png")
      }

      SignalDatabase.recipients.setBlocked(contact.id, true, System.currentTimeMillis())

      ActivityScenario.launch<ConversationSettingsActivity>(
        ConversationSettingsActivity.forRecipient(context, Recipient.resolved(contact.id))
      ).use { scenario ->
        scrollCollieSectionIntoView(loadedTitle = "Alex", sectionTitle = sectionTitle, sectionFooter = sectionFooter)
        compose.waitUntil(15_000) {
          ensureCollieSectionVisible(sectionTitle, sectionFooter)
          isDisplayed(sectionTitle) &&
            isDisplayed(sectionFooter) &&
            compose.onAllNodes(hasText(starredTitle) and hasText("1")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        compose.onNodeWithText(sectionTitle).assertIsDisplayed()
        compose.onNode(hasText(starredTitle) and hasText("1")).assertIsDisplayed()
        compose.onNodeWithText(sectionFooter).assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText(textFiltersTitle).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText(timerNoticesTitle).fetchSemanticsNodes().size)
        capture(scenario, "03-individual-blocked-collie-section.png")
      }
    } finally {
      insertedMessageIds.forEach { id -> runCatching { SignalDatabase.messages.deleteMessage(id) } }
      runCatching { SignalDatabase.recipients.setBlocked(contact.id, previousBlocked, 0L) }
      SignalStore.labs.starredMessages = previousStarredEnabled
      SignalStore.misc.groupHubs = previousHubs
      SignalStore.settings.isScreenSecurityEnabled = previousScreenSecurity
      ScreenLockController.enableAutoLock(previousAutoLock)
      ScreenLockController.lockScreenAtStart = previousLockAtStart
    }
  }

  private fun insertMessage(from: RecipientId, threadId: Long, time: Long, body: String): Long {
    val message = IncomingMessage(
      type = MessageType.NORMAL,
      from = from,
      sentTimeMillis = time,
      serverTimeMillis = time,
      receivedTimeMillis = time,
      body = body
    )
    return SignalDatabase.messages.insertMessageInbox(message, threadId).get().messageId
  }

  private fun scrollCollieSectionIntoView(loadedTitle: String, sectionTitle: String, sectionFooter: String) {
    compose.waitUntil(15_000) {
      compose.onAllNodesWithText(loadedTitle).fetchSemanticsNodes().isNotEmpty() &&
        compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().singleOrNull()?.let { node ->
          val rows = node.config.getOrNull(SemanticsProperties.CollectionInfo)?.rowCount ?: 0
          rows > 0 && node.boundsInRoot.width > 0f && node.boundsInRoot.height > 0f
        } == true
    }
    compose.onNode(hasScrollAction()).performScrollToNode(hasText(sectionTitle))
    compose.waitForIdle()
    ensureCollieSectionVisible(sectionTitle, sectionFooter)
  }

  private fun ensureCollieSectionVisible(sectionTitle: String, sectionFooter: String) {
    if (compose.onAllNodesWithText(sectionTitle).fetchSemanticsNodes().isEmpty()) {
      compose.onNode(hasScrollAction()).performScrollToNode(hasText(sectionTitle))
      compose.waitForIdle()
    }
    repeat(12) {
      if (isDisplayed(sectionFooter)) {
        return
      }
      compose.onNode(hasScrollAction()).performTouchInput {
        swipeUp(startY = bottom * 0.65f, endY = bottom * 0.48f)
      }
      compose.waitForIdle()
    }
  }

  private fun isDisplayed(text: String): Boolean {
    return runCatching { compose.onNodeWithText(text).assertIsDisplayed() }.isSuccess
  }

  private fun <T : Activity> capture(scenario: ActivityScenario<T>, name: String) {
    compose.waitForIdle()
    instrumentation.waitForIdleSync()
    compose.waitUntil(5_000) { instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == context.packageName }

    val frameCommitted = CountDownLatch(1)
    scenario.onActivity { activity ->
      assertEquals("Screen security is disabled only for evidence capture", 0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
      val view = activity.window.decorView
      assertTrue("Evidence capture requires an attached hardware-rendered window", view.isAttachedToWindow && view.isHardwareAccelerated)
      view.viewTreeObserver.registerFrameCommitCallback { frameCommitted.countDown() }
      view.invalidate()
    }
    assertTrue("Settings frame must commit before capture", frameCommitted.await(5, TimeUnit.SECONDS))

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
        val directory = File(parent, "conversation-settings-collie")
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
