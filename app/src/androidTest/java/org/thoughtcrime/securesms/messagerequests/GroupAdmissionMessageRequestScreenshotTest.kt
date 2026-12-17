/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messagerequests

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.button.MaterialButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.core.models.recipients.RecipientId
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.signal.storageservice.storage.protos.groups.Member
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroup
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.ScreenLockController
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.database.MessageType
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.groups.v2.admission.GroupAdmission
import org.thoughtcrime.securesms.groups.v2.admission.GroupAdmissionMode
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.profiles.ProfileName
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.DisableAnimationsRule
import org.thoughtcrime.securesms.testing.GroupTestingUtils
import org.thoughtcrime.securesms.testing.SignalActivityRule
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Verifies held GV2 group admission checking vs review message request UI on API 35 TrailBlazer Beta
 * and captures deterministic screenshots with screen security temporarily disabled and restored.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 35, maxSdkVersion = 35)
class GroupAdmissionMessageRequestScreenshotTest {

  @get:Rule(order = 0)
  val animations = DisableAnimationsRule()

  @get:Rule(order = 1)
  val harness = SignalActivityRule(othersCount = 2, createGroup = false, networkEnabled = false)

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context get() = harness.context

  @Test
  fun checkingStateShowsCheckingCopyAndReviewMembershipButton() {
    assumeTrue("Requires TrailBlazer Beta groupAdmission", CollieFlags.groupAdmission)

    withHeldAdmissionEnvironment {
      val group = seedHeldGroup(
        title = "Neighborhood Watch",
        description = "Local neighborhood updates",
        needsServerSnapshot = true,
        sampleMessage = "Added you to share local updates for the block."
      )

      assertTrue("Held GV2 group must report isHeld=true", GroupAdmission.isHeld(group.groupId))
      assertNull("Unchecked GV2 snapshot must have null consentToken", GroupAdmission.consentToken(group.groupId))

      val state = MessageRequestRepository(context).getMessageRequestState(Recipient.resolved(group.recipientId), group.threadId)
      assertEquals(MessageRequestState.State.GROUP_V2_ADD, state.state)
      assertTrue("Expected checking state when consentToken is null", state.isGroupAdmissionChecking)
      assertFalse("Checking state must not be review state", state.isGroupAdmissionReview)

      val expectedCopy = context.getString(R.string.MessageRequestBottomView_group_admission_checking)
      val expectedRefreshText = context.getString(R.string.GroupAdmission__refresh_membership)

      openConversationAndCapture(group.recipientId, group.threadId, "01-held-group-checking.png") { activity ->
        val question = activity.findViewById<TextView>(R.id.message_request_question) ?: return@openConversationAndCapture false
        val refresh = activity.findViewById<MaterialButton>(R.id.message_request_refresh) ?: return@openConversationAndCapture false
        val accept = activity.findViewById<MaterialButton>(R.id.message_request_accept) ?: return@openConversationAndCapture false

        question.isShown &&
          question.text.toString() == expectedCopy &&
          refresh.isShown &&
          refresh.visibility == View.VISIBLE &&
          refresh.text.toString() == expectedRefreshText &&
          accept.visibility == View.GONE
      }
    }
  }

  @Test
  fun reviewStateShowsReviewCopyAndAcceptButton() {
    assumeTrue("Requires TrailBlazer Beta groupAdmission", CollieFlags.groupAdmission)

    withHeldAdmissionEnvironment {
      val group = seedHeldGroup(
        title = "Weekend Plans",
        description = "Saturday trail hike and lunch",
        needsServerSnapshot = false,
        sampleMessage = "Hey! Thinking about meeting at the trailhead at 9am."
      )

      assertTrue("Held GV2 group must report isHeld=true", GroupAdmission.isHeld(group.groupId))
      assertNotNull("Verified GV2 snapshot must provide a consentToken", GroupAdmission.consentToken(group.groupId))

      val state = MessageRequestRepository(context).getMessageRequestState(Recipient.resolved(group.recipientId), group.threadId)
      assertEquals(MessageRequestState.State.GROUP_V2_ADD, state.state)
      assertFalse("Review state must not be checking state", state.isGroupAdmissionChecking)
      assertTrue("Expected review state when consentToken is present", state.isGroupAdmissionReview)

      val expectedCopy = context.getString(R.string.MessageRequestBottomView_group_admission_review)
      val expectedAcceptText = context.getString(R.string.MessageRequestBottomView_accept)

      openConversationAndCapture(group.recipientId, group.threadId, "02-held-group-review.png") { activity ->
        val question = activity.findViewById<TextView>(R.id.message_request_question) ?: return@openConversationAndCapture false
        val refresh = activity.findViewById<MaterialButton>(R.id.message_request_refresh) ?: return@openConversationAndCapture false
        val accept = activity.findViewById<MaterialButton>(R.id.message_request_accept) ?: return@openConversationAndCapture false

        question.isShown &&
          question.text.toString() == expectedCopy &&
          accept.isShown &&
          accept.visibility == View.VISIBLE &&
          accept.text.toString() == expectedAcceptText &&
          refresh.visibility == View.GONE
      }
    }
  }

  private fun withHeldAdmissionEnvironment(block: () -> Unit) {
    val previousScreenSecurity = SignalStore.settings.isScreenSecurityEnabled
    val previousAutoLock = ScreenLockController.autoLock
    val previousLockAtStart = ScreenLockController.lockScreenAtStart
    val previousMode = GroupAdmission.getSettings().mode

    try {
      SignalStore.settings.isScreenSecurityEnabled = false
      ScreenLockController.enableAutoLock(false)
      ScreenLockController.lockScreenAtStart = false
      GroupAdmission.setMode(GroupAdmissionMode.ASK_EVERY_TIME)

      SignalDatabase.recipients.setProfileName(harness.others[0], ProfileName.fromParts("Alex", ""))
      SignalDatabase.recipients.setProfileName(harness.others[1], ProfileName.fromParts("Sam", ""))

      block()
    } finally {
      restoreEverySetting(
        { GroupAdmission.setMode(previousMode) },
        { SignalStore.settings.isScreenSecurityEnabled = previousScreenSecurity },
        { ScreenLockController.enableAutoLock(previousAutoLock) },
        { ScreenLockController.lockScreenAtStart = previousLockAtStart },
        { SignalStore.blockUntilAllWritesFinished() }
      )
    }
  }

  private fun seedHeldGroup(
    title: String,
    description: String,
    needsServerSnapshot: Boolean,
    sampleMessage: String
  ): SeededGroup {
    val masterKey = GroupMasterKey(Random.nextBytes(GroupMasterKey.SIZE))
    val decryptedGroup = DecryptedGroup.Builder()
      .revision(1)
      .title(title)
      .description(description)
      .members(
        listOf(
          GroupTestingUtils.member(harness.self.requireAci(), revision = 0, role = Member.Role.DEFAULT),
          GroupTestingUtils.member(Recipient.resolved(harness.others[0]).requireAci(), revision = 0, role = Member.Role.ADMINISTRATOR),
          GroupTestingUtils.member(Recipient.resolved(harness.others[1]).requireAci(), revision = 0, role = Member.Role.DEFAULT)
        )
      )
      .needsServerSnapshot(needsServerSnapshot)
      .isPlaceholderGroup(false)
      .build()

    val groupId = requireNotNull(SignalDatabase.groups.create(masterKey, decryptedGroup, null))
    val recipientId = SignalDatabase.recipients.getOrInsertFromGroupId(groupId)
    SignalDatabase.recipients.setProfileSharing(recipientId, false)
    Recipient.live(recipientId).refresh()

    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(recipientId))
    val now = System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(2)
    SignalDatabase.messages.insertMessageInbox(
      IncomingMessage(
        type = MessageType.NORMAL,
        from = harness.others[0],
        sentTimeMillis = now,
        serverTimeMillis = now,
        receivedTimeMillis = now,
        groupId = groupId,
        body = sampleMessage
      ),
      threadId
    ).get()

    return SeededGroup(groupId, recipientId, threadId)
  }

  private fun openConversationAndCapture(
    recipientId: RecipientId,
    threadId: Long,
    fileName: String,
    isReady: (MainActivity) -> Boolean
  ) {
    val conversationIntent = ConversationIntents.createBuilderSync(context, recipientId, threadId).build()
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      scenario.onActivity { activity ->
        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val launcherIntent = activity.intent
        instrumentation.callActivityOnNewIntent(activity, Intent(conversationIntent))
        activity.intent = launcherIntent
      }

      awaitCondition("message request bottom bar ready for $fileName") {
        var ready = false
        scenario.onActivity { activity ->
          activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
          ready = isReady(activity)
        }
        ready
      }

      capture(scenario, fileName)
    }
  }

  private fun awaitCondition(description: String, condition: () -> Boolean) {
    val deadline = SystemClock.uptimeMillis() + 20_000
    while (SystemClock.uptimeMillis() < deadline) {
      if (condition()) return
      SystemClock.sleep(100)
    }
    error("Timed out waiting for $description")
  }

  private fun capture(scenario: ActivityScenario<MainActivity>, fileName: String) {
    instrumentation.waitForIdleSync()
    awaitCondition("app window in foreground for $fileName") {
      instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == context.packageName
    }

    val frameCommitted = CountDownLatch(1)
    scenario.onActivity { activity ->
      assertEquals(
        "Screen security must be disabled only for evidence capture",
        0,
        activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE
      )
      val decor = activity.window.decorView
      assertTrue("Evidence capture requires an attached hardware-rendered window", decor.isAttachedToWindow && decor.isHardwareAccelerated)
      decor.viewTreeObserver.registerFrameCommitCallback { frameCommitted.countDown() }
      decor.invalidate()
    }
    assertTrue("Rendered conversation frame must commit before capture", frameCommitted.await(5, TimeUnit.SECONDS))

    val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot()) { "Could not capture $fileName" }
    try {
      var visible = 0
      for (y in 0 until screenshot.height step 8) {
        for (x in 0 until screenshot.width step 8) {
          if (screenshot.getPixel(x, y) != Color.BLACK) visible++
        }
      }
      assertTrue("Screenshot $fileName must contain rendered app content", visible > 100)

      val additionalOutput = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let(::File)
      for (parent in listOfNotNull(context.getExternalFilesDir(null), additionalOutput).distinct()) {
        val directory = File(parent, OUTPUT_DIR)
        assertTrue(directory.isDirectory || directory.mkdirs())
        File(directory, fileName).outputStream().use { output ->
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

  private data class SeededGroup(
    val groupId: GroupId.V2,
    val recipientId: RecipientId,
    val threadId: Long
  )

  companion object {
    private const val OUTPUT_DIR = "group-admission-policy-proof"
  }
}
