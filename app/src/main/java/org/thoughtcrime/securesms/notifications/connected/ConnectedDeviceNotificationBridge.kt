/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.notifications.connected

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.graphics.Color
import android.os.Build
import androidx.annotation.WorkerThread
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.signal.core.util.PendingIntentFlags
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.ScreenLockController
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.keyvalue.AndroidAutoValues
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.notifications.NotificationChannels
import org.thoughtcrime.securesms.notifications.v2.ConversationId
import org.thoughtcrime.securesms.notifications.v2.DefaultMessageNotifier
import org.thoughtcrime.securesms.notifications.v2.NotificationConversation
import org.thoughtcrime.securesms.notifications.v2.NotificationPendingIntentHelper
import org.thoughtcrime.securesms.notifications.v2.NotificationState
import org.thoughtcrime.securesms.preferences.widgets.NotificationPrivacyPreference
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.recipients.RecipientUtil
import org.thoughtcrime.securesms.service.KeyCachingService

/**
 * Connects Android/Collie runtime state to [ConnectedDeviceNotificationPolicy] and builds
 * clean-room reduced notifications when exposure must be restricted.
 */
object ConnectedDeviceNotificationBridge {

  const val EXTRA_ACTION_TOKEN = "collie_notification_action_token"

  data class ConfigurationSnapshot(
    val projectionState: ProjectionState,
    val policyRevision: Long,
    val accountRevoked: Boolean
  )

  @WorkerThread
  @JvmStatic
  fun currentConfigurationSnapshot(context: Context): ConfigurationSnapshot {
    if (!CollieFlags.androidAuto) {
      return ConfigurationSnapshot(
        projectionState = ProjectionState.UNAVAILABLE,
        policyRevision = 0L,
        accountRevoked = false
      )
    }

    CarProjectionDetector.ensureObserving(context)
    return ConfigurationSnapshot(
      projectionState = CarProjectionDetector.queryState(context),
      policyRevision = AndroidAutoValues.policyRevision,
      accountRevoked = NotificationActionGuard.isAccountRevoked()
    )
  }

  @WorkerThread
  @JvmStatic
  fun evaluateConversation(
    context: Context,
    conversation: NotificationConversation,
    projectionState: ProjectionState = CarProjectionDetector.queryState(context)
  ): ConversationExposureDecision {
    val recipient = conversation.recipient
    val convContext = buildConversationContext(
      conversationId = conversation.thread,
      recipient = recipient
    )
    val itemContexts = conversation.notificationItems.map { it.toPolicyContext(context) }

    return ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = CollieFlags.androidAuto,
      projectionState = projectionState,
      passphraseLocked = KeyCachingService.isLocked(),
      screenLocked = ScreenLockController.lockScreenAtStart,
      globalPrivacy = SignalStore.settings.messageNotificationsPrivacy.toGlobalPrivacy(),
      settings = if (CollieFlags.androidAuto) SignalStore.androidAuto.snapshot() else ConnectedDevicePolicySettings(),
      accountRevoked = NotificationActionGuard.isAccountRevoked(),
      conversation = convContext,
      items = itemContexts
    )
  }

  @WorkerThread
  @JvmStatic
  fun evaluateThreadForAction(
    context: Context,
    conversationId: ConversationId,
    recipient: Recipient,
    messageIds: List<Long>
  ): ConversationExposureDecision {
    val convContext = buildConversationContext(
      conversationId = conversationId,
      recipient = recipient
    )

    val items = messageIds.mapNotNull { id ->
      try {
        val record = SignalDatabase.messages.getMessageRecord(id)
        MessagePolicyContext(
          id = record.id,
          timestamp = record.dateReceived,
          isReaction = false,
          isDisappearingMessage = record.expiresIn > 0,
          hasDisappearingExpiry = record.expireStarted > 0,
          isViewOnce = record.isViewOnce,
          isEphemeralEvent = record.isExpirationTimerUpdate,
          hasQuotedSensitiveContent = false,
          canReply = true
        )
      } catch (_: Throwable) {
        null
      }
    }

    return ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = CollieFlags.androidAuto,
      projectionState = CarProjectionDetector.queryState(context),
      passphraseLocked = KeyCachingService.isLocked(),
      screenLocked = ScreenLockController.lockScreenAtStart,
      globalPrivacy = SignalStore.settings.messageNotificationsPrivacy.toGlobalPrivacy(),
      settings = if (CollieFlags.androidAuto) SignalStore.androidAuto.snapshot() else ConnectedDevicePolicySettings(),
      accountRevoked = NotificationActionGuard.isAccountRevoked(),
      conversation = convContext,
      items = items
    )
  }

  @WorkerThread
  @JvmStatic
  fun evaluateUnreadReminder(
    context: Context,
    threadId: Long,
    recipient: Recipient
  ): ConversationExposureDecision {
    val convContext = buildConversationContext(
      conversationId = ConversationId.forConversation(threadId),
      recipient = recipient
    )
    val hasUnreadSensitive = SignalDatabase.messages.hasUnreadExcludedMessageThrough(
      threadId = threadId,
      maxDateReceived = Long.MAX_VALUE,
      allowedMessageIds = emptyList()
    )
    // Synthetic placeholder item representing unread messages in this thread so conversation-level
    // and message-level exclusions (disappearing, view-once, archived, message request, blocked)
    // and connected-mode caps apply accurately to unread reminders.
    val placeholder = listOf(
      MessagePolicyContext(
        id = -threadId,
        timestamp = System.currentTimeMillis(),
        isDisappearingMessage = recipient.expiresInSeconds > 0 || hasUnreadSensitive,
        isViewOnce = hasUnreadSensitive,
        canReply = false
      )
    )
    return ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = CollieFlags.androidAuto,
      projectionState = CarProjectionDetector.queryState(context),
      passphraseLocked = KeyCachingService.isLocked(),
      screenLocked = ScreenLockController.lockScreenAtStart,
      globalPrivacy = SignalStore.settings.messageNotificationsPrivacy.toGlobalPrivacy(),
      settings = if (CollieFlags.androidAuto) SignalStore.androidAuto.snapshot() else ConnectedDevicePolicySettings(),
      accountRevoked = NotificationActionGuard.isAccountRevoked(),
      conversation = convContext,
      items = placeholder
    )
  }

  /**
   * Clean-room builder for reduced conversation notifications (`NONE` or `SENDER_ONLY`).
   * Starts from an empty [NotificationCompat.Builder] so no MessagingStyle, People, shortcutId,
   * locusId, bubble metadata, avatar, ticker preview, or reply/wearable actions can leak.
   * Preserves the conversation's channel so muted per-chat channels never alert via the default channel.
   */
  @JvmStatic
  fun buildReducedConversationNotification(
    context: Context,
    conversation: NotificationConversation,
    decision: ConversationExposureDecision,
    shouldAlert: Boolean
  ): Notification {
    val channelId = conversation.getChannelId()
    val effectiveShouldAlert = shouldAlert && !conversation.recipient.isMuted

    val title: CharSequence = when (decision.visibility) {
      VisibleFields.SENDER_ONLY -> conversation.getContentTitle(context)
      else -> context.getString(R.string.app_name)
    }

    val contentText: CharSequence = context.getString(R.string.SingleRecipientNotificationBuilder_new_message)
    val contentIntent: PendingIntent? = if (decision.visibility == VisibleFields.NONE) {
      NotificationPendingIntentHelper.getActivity(context, 0, MainActivity.clearTop(context), PendingIntentFlags.mutable())
    } else {
      conversation.getPendingIntent(context)
    }

    val builder = NotificationCompat.Builder(context, channelId)
      .setSmallIcon(R.drawable.ic_notification)
      .setColor(ContextCompat.getColor(context, R.color.notification_background_ultramarine))
      .setCategory(NotificationCompat.CATEGORY_MESSAGE)
      .setGroup(DefaultMessageNotifier.NOTIFICATION_GROUP)
      .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
      .setContentTitle(title)
      .setContentText(contentText)
      .setContentIntent(contentIntent)
      .setDeleteIntent(conversation.getDeleteIntent(context))
      .setSortKey(conversation.sortKey.toString())
      .setWhen(conversation.getWhen())
      .setOnlyAlertOnce(!effectiveShouldAlert)
      .setSilent(!effectiveShouldAlert)
      .setLocalOnly(decision.localOnly)
      .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
      .setPriority(SignalStore.settings.messageNotificationPriority)

    applyLights(builder)
    return builder.build()
  }

  /**
   * Clean-room builder for reduced summary notifications so excluded threads never leak into
   * summary sender text, ticker, counts, or "Mark all as read".
   */
  @JvmStatic
  fun buildReducedSummaryNotification(
    context: Context,
    state: NotificationState,
    decision: SummaryExposureDecision,
    hasNewAlerts: Boolean
  ): Notification {
    val builder = NotificationCompat.Builder(context, NotificationChannels.getInstance().messagesChannel)
      .setSmallIcon(R.drawable.ic_notification)
      .setColor(ContextCompat.getColor(context, R.color.notification_background_ultramarine))
      .setCategory(NotificationCompat.CATEGORY_MESSAGE)
      .setGroup(DefaultMessageNotifier.NOTIFICATION_GROUP)
      .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
      .setGroupSummary(true)
      .setContentTitle(context.getString(R.string.app_name))
      .setContentText(context.getString(R.string.SingleRecipientNotificationBuilder_new_message))
      .setContentIntent(NotificationPendingIntentHelper.getActivity(context, 0, MainActivity.clearTop(context), PendingIntentFlags.mutable()))
      .setDeleteIntent(state.getDeleteIntent(context))
      .setOnlyAlertOnce(!hasNewAlerts)
      .setSilent(!hasNewAlerts)
      .setLocalOnly(decision.localOnly)
      .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
      .setPriority(SignalStore.settings.messageNotificationPriority)

    state.mostRecentNotification?.timestamp?.takeIf { it != 0L }?.let { builder.setWhen(it) }
    applyLights(builder)
    return builder.build()
  }

  /**
   * Used by [org.thoughtcrime.securesms.util.ConversationUtil] when publishing dynamic shortcuts
   * on devices without a passphrase lock. Preserves existing passphrase suppression separately.
   */
  @WorkerThread
  @JvmStatic
  fun shouldExcludeShortcut(recipient: Recipient): Boolean {
    if (!CollieFlags.androidAuto || !SignalStore.isInitialized) {
      return false
    }
    if (NotificationActionGuard.isAccountRevoked()) {
      return true
    }
    val settings = SignalStore.androidAuto.snapshot()
    if (recipient.isBlocked) return true
    if (settings.excludeArchived && SignalDatabase.threads.isArchived(recipient.id)) return true
    if (settings.excludeDisappearing && recipient.expiresInSeconds > 0) return true
    if (settings.excludeMessageRequests) {
      val threadId = SignalDatabase.threads.getThreadIdFor(recipient.id)
      if (threadId != null && !RecipientUtil.isMessageRequestAccepted(threadId)) {
        return true
      }
    }
    return false
  }

  private fun buildConversationContext(
    conversationId: ConversationId,
    recipient: Recipient
  ): ConversationPolicyContext {
    val isArchived = SignalDatabase.threads.isArchived(recipient.id)
    val isMessageRequestUnaccepted = !RecipientUtil.isMessageRequestAccepted(conversationId.threadId)
    val isAnnouncementNonAdmin = if (recipient.isPushV2Group) {
      val group = SignalDatabase.groups.getGroup(recipient.requireGroupId())
      group.isPresent && group.get().isAnnouncementGroup && !group.get().isAdmin(Recipient.self())
    } else {
      false
    }

    return ConversationPolicyContext(
      threadId = conversationId.threadId,
      isArchived = isArchived,
      isMessageRequestUnaccepted = isMessageRequestUnaccepted,
      isBlocked = recipient.isBlocked,
      isMuted = recipient.isMuted,
      isGroup = recipient.isGroup,
      isPushV1Group = recipient.isPushV1Group,
      isAnnouncementNonAdmin = isAnnouncementNonAdmin,
      isGroupStory = conversationId.groupStoryId != null,
      chatDisappearingTimerSeconds = recipient.expiresInSeconds
    )
  }

  private fun applyLights(builder: NotificationCompat.Builder) {
    if (Build.VERSION.SDK_INT >= 26) return
    val ledColor: String = SignalStore.settings.messageLedColor
    if (ledColor != "none") {
      var blinkPattern = SignalStore.settings.messageLedBlinkPattern
      if (blinkPattern == "custom") {
        blinkPattern = SignalStore.settings.messageLedBlinkPatternCustom
      }
      val parts = blinkPattern.split(",")
      if (parts.size == 2) {
        builder.setLights(Color.parseColor(ledColor), parts[0].toInt(), parts[1].toInt())
      }
    }
  }

  private fun NotificationPrivacyPreference.toGlobalPrivacy(): GlobalNotificationPrivacy {
    return when {
      isDisplayContact && isDisplayMessage -> GlobalNotificationPrivacy.ALL
      isDisplayMessageOnly -> GlobalNotificationPrivacy.MESSAGE_ONLY
      isDisplayContact -> GlobalNotificationPrivacy.CONTACT_ONLY
      else -> GlobalNotificationPrivacy.NOTHING
    }
  }
}
