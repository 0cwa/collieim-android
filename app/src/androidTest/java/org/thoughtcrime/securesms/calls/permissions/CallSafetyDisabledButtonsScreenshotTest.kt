/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.calls.permissions

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.core.view.MenuItemCompat
import androidx.core.view.ViewCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.core.ui.BottomSheetUtil
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.ScreenLockController
import org.thoughtcrime.securesms.components.settings.conversation.ConversationSettingsActivity
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.conversation.ConversationOptionsMenu
import org.thoughtcrime.securesms.database.MessageType
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.profiles.ProfileName
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.recipients.ui.bottomsheet.RecipientBottomSheetDialogFragment
import org.thoughtcrime.securesms.testing.DisableAnimationsRule
import org.thoughtcrime.securesms.testing.SignalActivityRule
import org.thoughtcrime.securesms.testing.actions.scrollToDescendant
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Verifies and captures API 35 TrailBlazer Beta screenshots of the proactive disabled outgoing call
 * buttons across the 1:1 conversation toolbar, individual conversation settings CallBar, and
 * recipient bottom sheet when device calling is disabled.
 *
 * Screenshots are written under `call-safety-proof/` in app-private external files storage (and
 * `additionalTestOutputDir` when supplied by the instrumentation runner).
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 35, maxSdkVersion = 35)
class CallSafetyDisabledButtonsScreenshotTest {

  @get:Rule(order = 0)
  val animations = DisableAnimationsRule()

  @get:Rule(order = 1)
  val harness = SignalActivityRule(othersCount = 1, networkEnabled = false)

  @get:Rule(order = 2)
  val compose = createEmptyComposeRule()

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context get() = harness.context

  @Test
  fun disabledCallButtonsAcrossConversationSurfaces() {
    assumeTrue("Requires TrailBlazer Beta callSafety", CollieFlags.callSafety)

    val contactId = harness.others.first()
    val previous = CallPermissions.settings()
    val previousScreenSecurity = SignalStore.settings.isScreenSecurityEnabled
    val previousAutoLock = ScreenLockController.autoLock
    val previousLockAtStart = ScreenLockController.lockScreenAtStart
    assertTrue("The synthetic local account must have readable call permissions", previous.available)

    val insertedMessageIds = mutableListOf<Long>()
    val disabledReason = context.getString(R.string.CallPermissions__calling_disabled_on_device)

    try {
      SignalStore.settings.isScreenSecurityEnabled = false
      ScreenLockController.enableAutoLock(false)
      ScreenLockController.lockScreenAtStart = false
      CallPermissions.setAllCallingDisabled(true)
      assertTrue("Device calling must be disabled before launching UI", CallPermissions.settings().allCallingDisabled)

      SignalDatabase.recipients.setProfileName(contactId, ProfileName.fromParts("Alex", ""))
      val contact = Recipient.resolved(contactId)
      val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(contact)
      val baseTimestamp = System.currentTimeMillis() - 60_000L
      val incomingText = "Hey! Free for a quick call later?"
      val replyText = "Calling is disabled on this device right now, let's text here."

      val incoming = IncomingMessage(
        type = MessageType.NORMAL,
        from = contactId,
        sentTimeMillis = baseTimestamp,
        serverTimeMillis = baseTimestamp,
        receivedTimeMillis = baseTimestamp,
        body = incomingText
      )
      insertedMessageIds += SignalDatabase.messages.insertMessageInbox(incoming, threadId).get().messageId

      val outgoing = OutgoingMessage.text(contact, replyText, expiresIn = 0, sentTimeMillis = baseTimestamp + 1_000L)
      val outgoingId = SignalDatabase.messages.insertMessageOutbox(outgoing, threadId).messageId
      SignalDatabase.messages.markAsSent(outgoingId)
      insertedMessageIds += outgoingId
      SignalDatabase.threads.setRead(threadId)

      val conversationIntent = ConversationIntents.createBuilderSync(context, contactId, threadId).build()
      ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        scenario.onActivity { activity ->
          val launcherIntent = activity.intent
          instrumentation.callActivityOnNewIntent(activity, Intent(conversationIntent))
          activity.intent = launcherIntent
        }

        scrollToDescendant(R.id.conversation_item_recycler, withText(replyText), timeoutMs = 20_000)

        waitUntilCondition(15_000, "Conversation toolbar call buttons should render as disabled and dimmed") {
          val ready = AtomicBoolean(false)
          scenario.onActivity { activity ->
            val toolbar = findConversationToolbar(activity.window.decorView) ?: return@onActivity
            val videoItem = toolbar.menu.findItem(R.id.menu_video_secure) ?: return@onActivity
            val audioItem = toolbar.menu.findItem(R.id.menu_call_secure) ?: return@onActivity
            val videoView = toolbar.findViewById<View>(R.id.menu_video_secure) ?: return@onActivity
            val audioView = toolbar.findViewById<View>(R.id.menu_call_secure) ?: return@onActivity
            ready.set(
              videoItem.isVisible &&
                audioItem.isVisible &&
                !videoItem.isEnabled &&
                !audioItem.isEnabled &&
                videoItem.icon?.alpha == ConversationOptionsMenu.DISABLED_MENU_ICON_ALPHA &&
                audioItem.icon?.alpha == ConversationOptionsMenu.DISABLED_MENU_ICON_ALPHA &&
                videoView.isShown &&
                audioView.isShown &&
                !videoView.isEnabled &&
                !audioView.isEnabled
            )
          }
          ready.get()
        }

        scenario.onActivity { activity ->
          val toolbar = requireNotNull(findConversationToolbar(activity.window.decorView)) {
            "Expected conversation toolbar with call menu items"
          }
          val videoItem = requireNotNull(toolbar.menu.findItem(R.id.menu_video_secure))
          val audioItem = requireNotNull(toolbar.menu.findItem(R.id.menu_call_secure))
          assertTrue(videoItem.isVisible)
          assertTrue(audioItem.isVisible)
          assertFalse("Toolbar video call button must be disabled", videoItem.isEnabled)
          assertFalse("Toolbar voice call button must be disabled", audioItem.isEnabled)
          assertEquals(ConversationOptionsMenu.DISABLED_MENU_ICON_ALPHA, videoItem.icon?.alpha)
          assertEquals(ConversationOptionsMenu.DISABLED_MENU_ICON_ALPHA, audioItem.icon?.alpha)
          assertEquals(disabledReason, MenuItemCompat.getTooltipText(videoItem)?.toString())
          assertEquals(disabledReason, MenuItemCompat.getTooltipText(audioItem)?.toString())

          val videoView = requireNotNull(toolbar.findViewById<View>(R.id.menu_video_secure))
          val audioView = requireNotNull(toolbar.findViewById<View>(R.id.menu_call_secure))
          assertTrue(videoView.isShown)
          assertTrue(audioView.isShown)
          assertFalse(videoView.isEnabled)
          assertFalse(audioView.isEnabled)
        }

        capture(scenario, "01-conversation-toolbar-disabled-calls.png")

        scenario.onActivity { activity ->
          RecipientBottomSheetDialogFragment.show(activity.supportFragmentManager, contactId, null)
        }

        waitUntilCondition(15_000, "Recipient bottom sheet should display disabled call buttons and note") {
          val ready = AtomicBoolean(false)
          scenario.onActivity { activity ->
            val sheet = activity.supportFragmentManager
              .findFragmentByTag(BottomSheetUtil.STANDARD_BOTTOM_SHEET_FRAGMENT_TAG) as? RecipientBottomSheetDialogFragment
              ?: return@onActivity
            val root = sheet.view ?: return@onActivity
            val dialogWindow = sheet.dialog?.window ?: return@onActivity
            if (!dialogWindow.decorView.isAttachedToWindow) return@onActivity

            val videoButton = root.findViewById<View>(R.id.start_video) ?: return@onActivity
            val audioButton = root.findViewById<View>(R.id.start_audio) ?: return@onActivity
            val messageButton = root.findViewById<View>(R.id.message) ?: return@onActivity
            val videoContainer = root.findViewById<View>(R.id.button_strip_video_container) ?: return@onActivity
            val audioContainer = root.findViewById<View>(R.id.button_strip_audio_container) ?: return@onActivity
            val note = root.findViewById<TextView>(R.id.rbs_calling_disabled_note) ?: return@onActivity

            ready.set(
              videoButton.isShown &&
                audioButton.isShown &&
                messageButton.isShown &&
                !videoButton.isEnabled &&
                !audioButton.isEnabled &&
                messageButton.isEnabled &&
                videoContainer.alpha == 0.5f &&
                audioContainer.alpha == 0.5f &&
                note.visibility == View.VISIBLE &&
                note.isShown &&
                note.text.toString() == disabledReason
            )
          }
          ready.get()
        }

        scenario.onActivity { activity ->
          val sheet = activity.supportFragmentManager
            .findFragmentByTag(BottomSheetUtil.STANDARD_BOTTOM_SHEET_FRAGMENT_TAG) as? RecipientBottomSheetDialogFragment
          assertNotNull("RecipientBottomSheetDialogFragment should be attached", sheet)
          val root = sheet!!.requireView()
          val videoButton = root.findViewById<View>(R.id.start_video)
          val audioButton = root.findViewById<View>(R.id.start_audio)
          val messageButton = root.findViewById<View>(R.id.message)
          val videoContainer = root.findViewById<View>(R.id.button_strip_video_container)
          val audioContainer = root.findViewById<View>(R.id.button_strip_audio_container)
          val messageContainer = root.findViewById<View>(R.id.button_strip_message_container)
          val note = root.findViewById<TextView>(R.id.rbs_calling_disabled_note)

          assertFalse("Recipient sheet video button must be disabled", videoButton.isEnabled)
          assertFalse("Recipient sheet audio button must be disabled", audioButton.isEnabled)
          assertTrue("Recipient sheet message button must remain enabled", messageButton.isEnabled)
          assertEquals(0.5f, videoContainer.alpha)
          assertEquals(0.5f, audioContainer.alpha)
          assertEquals(1.0f, messageContainer.alpha)
          assertEquals(disabledReason, ViewCompat.getStateDescription(videoButton)?.toString())
          assertEquals(disabledReason, ViewCompat.getStateDescription(audioButton)?.toString())
          assertEquals(View.VISIBLE, note.visibility)
          assertEquals(disabledReason, note.text.toString())
        }

        capture(
          scenario = scenario,
          name = "03-recipient-bottom-sheet-disabled-calls.png",
          targetWindowProvider = { activity ->
            val sheet = activity.supportFragmentManager
              .findFragmentByTag(BottomSheetUtil.STANDARD_BOTTOM_SHEET_FRAGMENT_TAG) as? RecipientBottomSheetDialogFragment
            sheet?.dialog?.window
          }
        )

        scenario.onActivity { activity ->
          val sheet = activity.supportFragmentManager
            .findFragmentByTag(BottomSheetUtil.STANDARD_BOTTOM_SHEET_FRAGMENT_TAG) as? RecipientBottomSheetDialogFragment
          sheet?.dismissAllowingStateLoss()
        }
      }

      ActivityScenario.launch<ConversationSettingsActivity>(
        ConversationSettingsActivity.forRecipient(context, contact)
      ).use { scenario ->
        val disabledCallButtonMatcher = SemanticsMatcher.expectValue(
          SemanticsProperties.StateDescription,
          disabledReason
        ) and isNotEnabled()

        compose.waitUntil(15_000) {
          compose.onAllNodesWithText(disabledReason).fetchSemanticsNodes().isNotEmpty() &&
            compose.onAllNodes(disabledCallButtonMatcher).fetchSemanticsNodes().size == 2
        }
        compose.waitForIdle()

        compose.onNodeWithText(disabledReason).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.ConversationSettingsFragment__video)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.ConversationSettingsFragment__audio)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.ConversationSettingsFragment__mute)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.ConversationSettingsFragment__search)).assertIsDisplayed()
        compose.onAllNodes(disabledCallButtonMatcher).assertCountEquals(2)
        assertTrue(
          "Non-call actions in ConversationSettings should stay enabled",
          compose.onAllNodes(hasClickAction() and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        )

        capture(scenario, "02-conversation-settings-call-bar-disabled.png", awaitCompose = true)
      }
    } finally {
      restoreEverySetting(
        { CallPermissions.setAllCallingDisabled(previous.allCallingDisabled) },
        { SignalStore.settings.isScreenSecurityEnabled = previousScreenSecurity },
        { ScreenLockController.enableAutoLock(previousAutoLock) },
        { ScreenLockController.lockScreenAtStart = previousLockAtStart },
        { insertedMessageIds.asReversed().forEach { SignalDatabase.messages.deleteMessage(it) } }
      )
    }
  }

  private fun findConversationToolbar(root: View): Toolbar? {
    if (root is Toolbar && root.menu.findItem(R.id.menu_video_secure) != null) {
      return root
    }
    if (root is ViewGroup) {
      for (index in 0 until root.childCount) {
        val match = findConversationToolbar(root.getChildAt(index))
        if (match != null) return match
      }
    }
    return null
  }

  private fun waitUntilCondition(timeoutMs: Long, message: String, condition: () -> Boolean) {
    val deadline = SystemClock.uptimeMillis() + timeoutMs
    while (SystemClock.uptimeMillis() < deadline) {
      if (condition()) return
      instrumentation.waitForIdleSync()
      SystemClock.sleep(100)
    }
    assertTrue(message, condition())
  }

  private fun <T : Activity> capture(
    scenario: ActivityScenario<T>,
    name: String,
    awaitCompose: Boolean = false,
    targetWindowProvider: (T) -> Window? = { it.window }
  ) {
    if (awaitCompose) {
      compose.waitForIdle()
    }
    instrumentation.waitForIdleSync()
    waitUntilCondition(5_000, "Target package window must be active before capture") {
      instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == context.packageName
    }

    var activityHadSecureFlag = false
    var targetHadSecureFlag = false
    val frameCommitted = CountDownLatch(1)
    try {
      scenario.onActivity { activity ->
        val activityWindow = activity.window
        val targetWindow = targetWindowProvider(activity) ?: activityWindow
        activityHadSecureFlag = (activityWindow.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        targetHadSecureFlag = (targetWindow.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        if (activityHadSecureFlag) {
          activityWindow.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        if (targetWindow !== activityWindow && targetHadSecureFlag) {
          targetWindow.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        assertEquals(
          "Screen security must be cleared for evidence capture",
          0,
          targetWindow.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE
        )
        val view = targetWindow.decorView
        assertTrue("Evidence capture requires an attached hardware-rendered window", view.isAttachedToWindow && view.isHardwareAccelerated)
        view.viewTreeObserver.registerFrameCommitCallback { frameCommitted.countDown() }
        view.invalidate()
      }
      assertTrue("The rendered frame must commit before capture ($name)", frameCommitted.await(5, TimeUnit.SECONDS))

      val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot()) {
        "Unable to capture screenshot $name"
      }
      try {
        var visible = 0
        for (y in 0 until screenshot.height step 8) {
          for (x in 0 until screenshot.width step 8) {
            if (screenshot.getPixel(x, y) != Color.BLACK) visible++
          }
        }
        assertTrue("The screenshot $name must contain actual app content", visible > 100)

        val additionalOutput = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let(::File)
        for (parent in listOfNotNull(context.getExternalFilesDir(null), additionalOutput).distinct()) {
          val directory = File(parent, "call-safety-proof")
          assertTrue(directory.isDirectory || directory.mkdirs())
          File(directory, name).outputStream().use { output ->
            assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, output))
          }
        }
      } finally {
        screenshot.recycle()
      }
    } finally {
      if (activityHadSecureFlag || targetHadSecureFlag) {
        scenario.onActivity { activity ->
          val activityWindow = activity.window
          val targetWindow = targetWindowProvider(activity) ?: activityWindow
          if (activityHadSecureFlag) {
            activityWindow.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
          }
          if (targetWindow !== activityWindow && targetHadSecureFlag) {
            targetWindow.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
          }
        }
      }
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
}
