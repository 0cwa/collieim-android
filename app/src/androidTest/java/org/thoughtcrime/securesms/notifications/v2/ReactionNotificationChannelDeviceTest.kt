package org.thoughtcrime.securesms.notifications.v2

import android.Manifest
import android.app.NotificationManager
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.core.util.ServiceUtil
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.database.MessageType
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.MessageId
import org.thoughtcrime.securesms.database.model.ReactionRecord
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.notifications.NotificationChannels
import org.thoughtcrime.securesms.notifications.NotificationIds
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.SignalActivityRule
import org.thoughtcrime.securesms.util.BubbleUtil
import java.io.File

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 35)
class ReactionNotificationChannelDeviceTest {

  @get:Rule
  val harness = SignalActivityRule(othersCount = 2, networkEnabled = false)

  @Test
  fun groupedNotificationsSwitchChannelsInBothDirections() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val mode = InstrumentationRegistry.getArguments().getString("reactionChannelMode", "default")
    val context = ContextThemeWrapper(harness.context, R.style.TextSecure_LightTheme)
    instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
    val notifications = ServiceUtil.getNotificationManager(context)
    val importance = notifications.getNotificationChannel(NotificationChannels.REACTIONS).importance
    when (mode) {
      "default" -> assertTrue(importance >= NotificationManager.IMPORTANCE_DEFAULT)
      "silent" -> assertEquals(NotificationManager.IMPORTANCE_LOW, importance)
      "blocked" -> assertEquals(NotificationManager.IMPORTANCE_NONE, importance)
      else -> error("Unknown Reactions channel mode: $mode")
    }
    val recipients = harness.others.map { Recipient.resolved(it) }
    val threads = recipients.map { SignalDatabase.threads.getOrCreateThreadIdFor(it) }
    val ids = threads.map { NotificationIds.getNotificationIdForThread(ConversationId.forConversation(it)) }
    val inserted = mutableSetOf<Long>()
    val reactedMessages = mutableListOf<Long>()
    val previousScreenSecurity = SignalStore.settings.isScreenSecurityEnabled
    val timestamp = System.currentTimeMillis() - 1_000
    val messagesChannel = NotificationChannels.getInstance().messagesChannel

    fun post(previous: NotificationState, expectedAlerts: Set<ConversationId>, notifiedTimestamp: Long): NotificationState {
      val state = NotificationStateProvider.constructNotificationState(emptyMap(), null)
      val result = NotificationFactory.notify(
        context = context,
        state = state,
        visibleThread = null,
        targetThread = null,
        defaultBubbleState = BubbleUtil.BubbleState.HIDDEN,
        lastAudibleNotification = 0,
        notificationConfigurationChanged = false,
        alertOverrides = emptySet(),
        previousState = previous,
        lastThreadNotification = mutableMapOf()
      )
      assertEquals(expectedAlerts, result.threadsWithNewAlerts)
      SignalDatabase.messages.setNotifiedTimestamp(notifiedTimestamp, state.notificationItems.map { it.id } + state.channelBlockedReactionIds)
      return state
    }

    try {
      SignalStore.settings.isScreenSecurityEnabled = false
      recipients.zip(threads).forEach { (recipient, thread) ->
        val outgoing = OutgoingMessage.text(recipient, "Are we still meeting today?", expiresIn = 0, sentTimeMillis = timestamp)
        val messageId = SignalDatabase.messages.insertMessageOutbox(outgoing, thread).messageId
        inserted += messageId
        reactedMessages += messageId
        SignalDatabase.messages.markAsSent(messageId)
        SignalDatabase.reactions.addReaction(MessageId(messageId), ReactionRecord("👍", recipient.id, timestamp + 1, timestamp + 1))
      }

      val conversationIds = threads.map { ConversationId.forConversation(it) }
      val reactionAlerts = if (mode == "default") conversationIds.toSet() else emptySet()
      val absent = mode == "blocked"
      val reactionOnly = post(NotificationState.EMPTY, reactionAlerts, timestamp + 10)
      if (absent) {
        assertEquals(reactedMessages.toSet(), reactionOnly.channelBlockedReactionIds)
      }
      val expectedReactionChannels = (ids + NotificationIds.MESSAGE_SUMMARY).associateWith { if (absent) null else NotificationChannels.REACTIONS }
      awaitChannels(expectedReactionChannels)
      captureNotificationShade("$mode-reactions-only")

      val incoming = IncomingMessage(
        type = MessageType.NORMAL,
        from = recipients.first().id,
        sentTimeMillis = timestamp + 2,
        serverTimeMillis = timestamp + 2,
        receivedTimeMillis = timestamp + 2,
        body = "Yes, see you at noon."
      )
      val incomingId = SignalDatabase.messages.insertMessageInbox(incoming, threads.first()).get().messageId
      inserted += incomingId

      val mixed = post(reactionOnly, setOf(conversationIds.first()), timestamp + 10)
      val summaryChannel = if (absent) null else messagesChannel
      awaitChannels(expectedReactionChannels + mapOf(ids.first() to messagesChannel, NotificationIds.MESSAGE_SUMMARY to summaryChannel))
      captureNotificationShade("$mode-messages-and-reactions")

      SignalDatabase.reactions.addReaction(
        MessageId(reactedMessages.first()),
        ReactionRecord("✅", recipients.first().id, timestamp + 20, timestamp + 20)
      )
      val mixedWithNewReaction = post(mixed, reactionAlerts.intersect(setOf(conversationIds.first())), timestamp + 30)
      awaitChannels(expectedReactionChannels + mapOf(ids.first() to messagesChannel, NotificationIds.MESSAGE_SUMMARY to summaryChannel))

      if (!absent) {
        SignalDatabase.messages.deleteMessage(incomingId)
        inserted -= incomingId
        post(mixedWithNewReaction, emptySet(), timestamp + 30)
        awaitChannels(expectedReactionChannels)
      }
    } finally {
      collapseNotificationShade()
      (ids + NotificationIds.MESSAGE_SUMMARY).forEach { notifications.cancel(it) }
      inserted.forEach { SignalDatabase.messages.deleteMessage(it) }
      SignalStore.settings.isScreenSecurityEnabled = previousScreenSecurity
    }
  }

  private fun awaitChannels(expected: Map<Int, String?>) {
    val notifications = ServiceUtil.getNotificationManager(harness.context)
    val deadline = SystemClock.elapsedRealtime() + 5_000
    var actual: Map<Int, String?>
    do {
      val active = notifications.activeNotifications.associate { it.id to it.notification.channelId }
      actual = expected.keys.associateWith { active[it] }
      if (expected == actual) {
        return
      }
      SystemClock.sleep(50)
    } while (SystemClock.elapsedRealtime() < deadline)
    assertEquals(expected, actual)
  }

  private fun captureNotificationShade(name: String) {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("cmd statusbar expand-notifications")).use { it.readBytes() }
    try {
      automation.waitForIdle(500, 5_000)
      val screenshot = checkNotNull(automation.takeScreenshot())
      val output = File(harness.context.filesDir, "reaction-channel-evidence").apply { mkdirs() }
      File(output, "$name.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    } finally {
      collapseNotificationShade()
    }
  }

  private fun collapseNotificationShade() {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("cmd statusbar collapse")).use { it.readBytes() }
  }
}
