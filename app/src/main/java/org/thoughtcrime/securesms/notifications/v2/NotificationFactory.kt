package org.thoughtcrime.securesms.notifications.v2

import android.annotation.TargetApi
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.TransactionTooLargeException
import androidx.annotation.WorkerThread
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.signal.core.util.PendingIntentFlags
import org.signal.core.util.ServiceUtil
import org.signal.core.util.concurrent.SignalExecutors
import org.signal.core.util.logging.Log
import org.signal.emoji.EmojiStrings
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.avatar.fallback.FallbackAvatar
import org.thoughtcrime.securesms.avatar.fallback.FallbackAvatarDrawable
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.conversation.colors.AvatarColor
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.InMemoryMessageRecord
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.notifications.NotificationChannels
import org.thoughtcrime.securesms.notifications.NotificationIds
import org.thoughtcrime.securesms.notifications.connected.ConnectedDeviceNotificationBridge
import org.thoughtcrime.securesms.notifications.connected.ConnectedDeviceNotificationPolicy
import org.thoughtcrime.securesms.notifications.connected.NotificationActionGuard
import org.thoughtcrime.securesms.notifications.connected.NotificationActionKind
import org.thoughtcrime.securesms.notifications.connected.VisibleFields
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.stories.my.MyStoriesActivity
import org.thoughtcrime.securesms.util.BubbleUtil
import org.thoughtcrime.securesms.util.ConversationUtil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import org.signal.core.ui.R as CoreUiR

/**
 * Given a notification state consisting of conversations of messages, show appropriate system notifications.
 */
object NotificationFactory {

  val TAG: String = Log.tag(NotificationFactory::class.java)

  private val INDIVIDUAL_THROTTLE: Duration = 5.seconds
  private val GROUP_THROTTLE: Duration = 20.seconds
  private val STILL_DECRYPTING_THROTTLE: Duration = 30.seconds

  data class Result(val threadsWithNewAlerts: Set<ConversationId>, val playedInChatSound: Boolean)

  @WorkerThread
  fun notify(
    context: Context,
    state: NotificationState,
    visibleThread: ConversationId?,
    targetThread: ConversationId?,
    defaultBubbleState: BubbleUtil.BubbleState,
    lastAudibleNotification: Long,
    notificationConfigurationChanged: Boolean,
    alertOverrides: Set<ConversationId>,
    previousState: NotificationState,
    lastThreadNotification: MutableMap<ConversationId, Long>
  ): Result {
    if (state.isEmpty) {
      Log.d(TAG, "State is empty, bailing")
      return Result(emptySet(), false)
    }

    val nonVisibleThreadCount: Int = state.conversations.count { it.thread != visibleThread }
    val visibleConversation = state.conversations.find { it.thread == visibleThread }
    val playedInChatSound = visibleConversation != null && playInChatSound(context, visibleConversation, lastAudibleNotification)
    val threadsWithNewAlerts = if (Build.VERSION.SDK_INT < 24) {
      notify19(
        context = context,
        state = state,
        visibleThread = visibleThread,
        targetThread = targetThread,
        defaultBubbleState = defaultBubbleState,
        alertOverrides = alertOverrides,
        nonVisibleThreadCount = nonVisibleThreadCount,
        lastThreadNotification = lastThreadNotification
      )
    } else {
      notify24(
        context = context,
        state = state,
        visibleThread = visibleThread,
        targetThread = targetThread,
        defaultBubbleState = defaultBubbleState,
        notificationConfigurationChanged = notificationConfigurationChanged,
        alertOverrides = alertOverrides,
        nonVisibleThreadCount = nonVisibleThreadCount,
        previousState = previousState,
        lastThreadNotification = lastThreadNotification
      )
    }
    return Result(threadsWithNewAlerts, playedInChatSound)
  }

  @WorkerThread
  private fun notify19(
    context: Context,
    state: NotificationState,
    visibleThread: ConversationId?,
    targetThread: ConversationId?,
    defaultBubbleState: BubbleUtil.BubbleState,
    alertOverrides: Set<ConversationId>,
    nonVisibleThreadCount: Int,
    lastThreadNotification: MutableMap<ConversationId, Long>
  ): Set<ConversationId> {
    val threadsThatNewlyAlerted: MutableSet<ConversationId> = mutableSetOf()

    if (nonVisibleThreadCount == 1) {
      state.conversations.first { it.thread != visibleThread }.let { conversation ->
        val shouldAlert = shouldAlert(conversation, lastThreadNotification.getOrDefault(conversation.thread, 0), alertOverrides.contains(conversation.thread))
        if (shouldAlert) {
          lastThreadNotification[conversation.thread] = System.currentTimeMillis()
        }

        notifyForConversation(
          context = context,
          conversation = conversation,
          targetThread = targetThread,
          defaultBubbleState = defaultBubbleState,
          shouldAlert = shouldAlert
        )
        if (conversation.getAlertItem() != null) {
          threadsThatNewlyAlerted += conversation.thread
        }
      }
    } else if (nonVisibleThreadCount > 1) {
      val nonVisibleConversations: List<NotificationConversation> = state.getNonVisibleConversation(visibleThread)
      threadsThatNewlyAlerted += nonVisibleConversations.filter { it.getAlertItem() != null }.map { it.thread }
      notifySummary(context = context, state = state.copy(conversations = nonVisibleConversations))
    }

    return threadsThatNewlyAlerted
  }

  @WorkerThread
  @TargetApi(24)
  private fun notify24(
    context: Context,
    state: NotificationState,
    visibleThread: ConversationId?,
    targetThread: ConversationId?,
    defaultBubbleState: BubbleUtil.BubbleState,
    notificationConfigurationChanged: Boolean,
    alertOverrides: Set<ConversationId>,
    nonVisibleThreadCount: Int,
    previousState: NotificationState,
    lastThreadNotification: MutableMap<ConversationId, Long>
  ): Set<ConversationId> {
    val threadsThatNewlyAlerted: MutableSet<ConversationId> = mutableSetOf()

    state.getNonVisibleConversation(visibleThread).forEach { conversation ->
      val needsGrantRefresh = CollieFlags.androidAuto && !NotificationActionGuard.hasLiveGrantFor(conversation.thread)
      if (notificationConfigurationChanged || needsGrantRefresh || conversation.hasNewNotifications() || alertOverrides.contains(conversation.thread) || !conversation.hasSameContent(previousState.getConversation(conversation.thread))) {
        if (conversation.getAlertItem() != null) {
          threadsThatNewlyAlerted += conversation.thread
        }

        try {
          val shouldAlert = shouldAlert(
            conversation = conversation,
            lastNotificationTimestamp = lastThreadNotification.getOrDefault(conversation.thread, 0),
            alertOverride = alertOverrides.contains(conversation.thread)
          )

          if (shouldAlert) {
            lastThreadNotification[conversation.thread] = System.currentTimeMillis()
          }

          notifyForConversation(
            context = context,
            conversation = conversation,
            targetThread = targetThread,
            defaultBubbleState = defaultBubbleState,
            shouldAlert = shouldAlert
          )
        } catch (e: SecurityException) {
          Log.w(TAG, "Too many pending intents device quirk", e)
        }
      }
    }

    if (nonVisibleThreadCount > 1 || ServiceUtil.getNotificationManager(context).isDisplayingSummaryNotification()) {
      notifySummary(context = context, state = state.copy(conversations = state.getNonVisibleConversation(visibleThread)))
    }

    return threadsThatNewlyAlerted
  }

  private fun shouldAlert(conversation: NotificationConversation, lastNotificationTimestamp: Long, alertOverride: Boolean): Boolean {
    val alertItem = conversation.getAlertItem(alertOverride) ?: return false
    val throttle: Duration = when {
      !AppDependencies.incomingMessageObserver.decryptionDrained -> STILL_DECRYPTING_THROTTLE
      conversation.recipient.isGroup && (alertItem as? MessageNotification)?.hasSelfMention != true && (alertItem as? MessageNotification)?.isReplyToSelf != true -> GROUP_THROTTLE
      else -> INDIVIDUAL_THROTTLE
    }
    val canAlertBasedOnTime: Boolean = lastNotificationTimestamp < System.currentTimeMillis() - throttle.inWholeMilliseconds || lastNotificationTimestamp > System.currentTimeMillis()
    val isUnreadNoteToSelf: Boolean = conversation.recipient.isSelf && (alertItem as? MessageNotification)?.isUnread == true

    return (canAlertBasedOnTime || alertOverride) && (!alertItem.authorRecipient.isSelf || isUnreadNoteToSelf)
  }

  @WorkerThread
  private fun notifyForConversation(
    context: Context,
    conversation: NotificationConversation,
    targetThread: ConversationId?,
    defaultBubbleState: BubbleUtil.BubbleState,
    shouldAlert: Boolean
  ) {
    if (conversation.notificationItems.isEmpty()) {
      return
    }

    val notificationId: Int = if (Build.VERSION.SDK_INT < 24) NotificationIds.MESSAGE_SUMMARY else conversation.notificationId

    val decision = if (CollieFlags.androidAuto) {
      ConnectedDeviceNotificationBridge.evaluateConversation(context, conversation)
    } else {
      null
    }

    if (decision != null) {
      if (decision.suppressCompletely) {
        NotificationActionGuard.retireForConversation(conversation.thread)
        NotificationManagerCompat.from(context).cancel(notificationId)
        return
      }
      if (decision.policyApplied && !decision.visibility.showsMessage) {
        NotificationActionGuard.retireForConversation(conversation.thread)
        val reduced = ConnectedDeviceNotificationBridge.buildReducedConversationNotification(
          context = context,
          conversation = conversation,
          decision = decision,
          shouldAlert = shouldAlert
        )
        NotificationManagerCompat.from(context).safelyNotify(conversation.recipient, notificationId, reduced)
        return
      }
    }

    val effectiveConversation = if (decision != null && decision.hasExclusions && decision.eligibleItemIds.isNotEmpty()) {
      val allowedIds = decision.eligibleItemIds.toSet()
      val filteredItems = conversation.notificationItems.filter { it.id in allowedIds }
      if (filteredItems.isEmpty()) {
        NotificationActionGuard.retireForConversation(conversation.thread)
        val reduced = ConnectedDeviceNotificationBridge.buildReducedConversationNotification(
          context = context,
          conversation = conversation,
          decision = decision.copy(visibility = VisibleFields.NONE),
          shouldAlert = shouldAlert
        )
        NotificationManagerCompat.from(context).safelyNotify(conversation.recipient, notificationId, reduced)
        return
      }
      conversation.copy(notificationItems = filteredItems)
    } else {
      conversation
    }

    val markReadToken = if (decision != null && decision.allowMarkAsRead) {
      NotificationActionGuard.issueSingleConversationGrant(
        kind = NotificationActionKind.MARK_READ,
        conversationId = effectiveConversation.thread,
        eligibleMessageIds = decision.eligibleItemIds,
        clearReactionsAndVotes = false
      )
    } else {
      if (decision != null) {
        NotificationActionGuard.retireForConversation(effectiveConversation.thread, NotificationActionKind.MARK_READ)
      }
      null
    }

    val replyToken = if (decision != null && decision.allowReply) {
      NotificationActionGuard.issueSingleConversationGrant(
        kind = NotificationActionKind.REPLY,
        conversationId = effectiveConversation.thread,
        eligibleMessageIds = decision.eligibleItemIds,
        clearReactionsAndVotes = false
      )
    } else {
      if (decision != null) {
        NotificationActionGuard.retireForConversation(effectiveConversation.thread, NotificationActionKind.REPLY)
      }
      null
    }

    val builder: NotificationBuilder = NotificationBuilder.create(context)

    builder.apply {
      setSmallIcon(R.drawable.ic_notification)
      setColor(ContextCompat.getColor(context, R.color.notification_background_ultramarine))
      setCategory(NotificationCompat.CATEGORY_MESSAGE)
      setGroup(DefaultMessageNotifier.NOTIFICATION_GROUP)
      setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
      setChannelId(effectiveConversation.getChannelId())
      setContentTitle(effectiveConversation.getContentTitle(context))
      setLargeIcon(effectiveConversation.getContactLargeIcon(context).toLargeBitmap(context))
      addPerson(effectiveConversation.recipient)

      if (effectiveConversation.thread.groupStoryId == null) {
        setShortcutId(ConversationUtil.getShortcutId(effectiveConversation.recipient))
        setLocusId(ConversationUtil.getShortcutId(effectiveConversation.recipient))
      }

      setContentInfo(effectiveConversation.messageCount.toString())
      setNumber(effectiveConversation.messageCount)
      setContentText(effectiveConversation.getContentText(context))
      setContentIntent(effectiveConversation.getPendingIntent(context))
      setDeleteIntent(effectiveConversation.getDeleteIntent(context))
      setSortKey(effectiveConversation.sortKey.toString())
      setWhen(effectiveConversation)
      addReplyActions(
        conversation = effectiveConversation,
        allowReply = decision?.allowReply ?: true,
        allowMarkAsRead = decision?.allowMarkAsRead ?: true,
        markReadToken = markReadToken,
        replyToken = replyToken
      )
      setOnlyAlertOnce(!shouldAlert)
      setSilent(!shouldAlert)
      setLocalOnly(decision?.localOnly ?: false)
      addMessages(effectiveConversation)
      setPriority(SignalStore.settings.messageNotificationPriority)
      setLights()
      setAlarms(effectiveConversation.recipient)
      setTicker(effectiveConversation.mostRecentNotification.getStyledPrimaryText(context, true))
      setBubbleMetadata(effectiveConversation, if (targetThread == effectiveConversation.thread) defaultBubbleState else BubbleUtil.BubbleState.HIDDEN)
    }

    if (effectiveConversation.isOnlyContactJoinedEvent) {
      builder.addTurnOffJoinedNotificationsAction(effectiveConversation.getTurnOffJoinedNotificationsIntent(context))
    }

    NotificationManagerCompat.from(context).safelyNotify(effectiveConversation.recipient, notificationId, builder.build())
  }

  private fun notifySummary(context: Context, state: NotificationState) {
    if (state.messageCount == 0) {
      return
    }

    val hasNewAlerts: Boolean = state.conversations.any { it.getAlertItem() != null }

    val summaryDecision = if (CollieFlags.androidAuto) {
      val pairedDecisions = state.conversations.map { it to ConnectedDeviceNotificationBridge.evaluateConversation(context, it) }
      val summary = ConnectedDeviceNotificationPolicy.evaluateSummary(flagEnabled = true, decisions = pairedDecisions.map { it.second })
      Pair(summary, pairedDecisions)
    } else {
      null
    }

    if (summaryDecision != null) {
      val (summary, _) = summaryDecision
      if (summary.suppressCompletely) {
        NotificationActionGuard.retireSummary()
        NotificationManagerCompat.from(context).cancel(NotificationIds.MESSAGE_SUMMARY)
        return
      }
      if (summary.policyApplied && !summary.visibility.showsMessage) {
        NotificationActionGuard.retireSummary()
        val reduced = ConnectedDeviceNotificationBridge.buildReducedSummaryNotification(
          context = context,
          state = state,
          decision = summary,
          hasNewAlerts = hasNewAlerts
        )
        NotificationManagerCompat.from(context).safelyNotify(null, NotificationIds.MESSAGE_SUMMARY, reduced)
        return
      }
    }

    val effectiveState = if (summaryDecision != null && (summaryDecision.first.excludedThreadIds.isNotEmpty() || summaryDecision.first.hasAnyExcludedItems)) {
      val decisionsByConversation = summaryDecision.second.associate { (conv, dec) -> conv.thread to dec }
      val filteredConvs = state.conversations.mapNotNull { conv ->
        val d = decisionsByConversation[conv.thread] ?: return@mapNotNull conv
        if (d.suppressCompletely || !d.visibility.showsMessage) {
          return@mapNotNull null
        }
        if (d.hasExclusions) {
          val allowedIds = d.eligibleItemIds.toSet()
          val keptItems = conv.notificationItems.filter { it.id in allowedIds }
          if (keptItems.isEmpty()) null else conv.copy(notificationItems = keptItems)
        } else {
          conv
        }
      }
      if (filteredConvs.isEmpty()) {
        NotificationActionGuard.retireSummary()
        val reduced = ConnectedDeviceNotificationBridge.buildReducedSummaryNotification(
          context = context,
          state = state,
          decision = summaryDecision.first.copy(visibility = VisibleFields.NONE),
          hasNewAlerts = hasNewAlerts
        )
        NotificationManagerCompat.from(context).safelyNotify(null, NotificationIds.MESSAGE_SUMMARY, reduced)
        return
      }
      state.copy(conversations = filteredConvs)
    } else {
      state
    }

    val summaryMarkReadToken = if (summaryDecision != null && summaryDecision.first.allowMarkAllAsRead) {
      val allowedConvs = effectiveState.conversations.map { it.thread }.toSet()
      val convToIds = summaryDecision.second
        .filter { (conv, d) -> conv.thread in allowedConvs && d.allowMarkAsRead && d.eligibleItemIds.isNotEmpty() }
        .associate { (conv, d) -> conv.thread to d.eligibleItemIds }
      NotificationActionGuard.issueSummaryGrant(
        kind = NotificationActionKind.MARK_READ,
        conversationsToMessageIds = convToIds,
        clearReactionsAndVotes = false
      )
    } else {
      if (summaryDecision != null) {
        NotificationActionGuard.retireSummary()
      }
      null
    }

    val builder: NotificationBuilder = NotificationBuilder.create(context)

    builder.apply {
      setSmallIcon(R.drawable.ic_notification)
      setColor(ContextCompat.getColor(context, R.color.notification_background_ultramarine))
      setCategory(NotificationCompat.CATEGORY_MESSAGE)
      setGroup(DefaultMessageNotifier.NOTIFICATION_GROUP)
      setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
      setChannelId(effectiveState.getSummaryChannelId())
      setContentTitle(context.getString(R.string.app_name))
      setContentIntent(NotificationPendingIntentHelper.getActivity(context, 0, MainActivity.clearTop(context), PendingIntentFlags.mutable()))
      setGroupSummary(true)
      setSubText(context.buildSummaryString(effectiveState.messageCount, effectiveState.threadCount))
      setContentInfo(effectiveState.messageCount.toString())
      setNumber(effectiveState.messageCount)
      setSummaryContentText(effectiveState.mostRecentSender)
      setDeleteIntent(effectiveState.getDeleteIntent(context))
      setWhen(effectiveState.mostRecentNotification)
      if (summaryDecision == null || summaryDecision.first.allowMarkAllAsRead) {
        addMarkAsReadAction(effectiveState, summaryMarkReadToken)
      }
      addMessages(effectiveState)
      setOnlyAlertOnce(!hasNewAlerts)
      setSilent(!hasNewAlerts)
      setLocalOnly(summaryDecision?.first?.localOnly ?: false)
      setPriority(SignalStore.settings.messageNotificationPriority)
      setLights()
      setAlarms(effectiveState.mostRecentSender)
      setTicker(effectiveState.mostRecentNotification?.getStyledPrimaryText(context, true))
    }

    Log.d(TAG, "showing summary notification")
    NotificationManagerCompat.from(context).safelyNotify(null, NotificationIds.MESSAGE_SUMMARY, builder.build())
  }

  private fun Context.buildSummaryString(messageCount: Int, threadCount: Int): String {
    val messageString = resources.getQuantityString(R.plurals.MessageNotifier_d_messages, messageCount, messageCount)
    val threadString = resources.getQuantityString(R.plurals.MessageNotifier_d_chats, threadCount, threadCount)
    return getString(R.string.MessageNotifier_s_in_s, messageString, threadString)
  }

  private fun playInChatSound(context: Context, conversation: NotificationConversation, lastAudibleNotification: Long): Boolean {
    if (!conversation.hasNewNotifications()) {
      return false
    }

    val reactionRingtone = if (NotificationChannels.supported() && conversation.notificationItems.any { it is ReactionNotification }) {
      NotificationChannels.getInstance().getReactionRingtone(conversation.recipient, conversation.reactionChannelId)
    } else {
      null
    }
    val alertItem = conversation.getAlertItem(allowReactions = reactionRingtone != Uri.EMPTY) ?: return false
    val ringtone = reactionRingtone.takeIf { alertItem is ReactionNotification }
    Log.internal().i(TAG, "Thread is visible, notifying in thread. notificationId: ${conversation.notificationId}")
    return notifyInThread(context, conversation.recipient, lastAudibleNotification, ringtone)
  }

  private fun notifyInThread(context: Context, recipient: Recipient, lastAudibleNotification: Long, reactionRingtone: Uri? = null): Boolean {
    if (!NotificationChannels.getInstance().areNotificationsEnabled() ||
      !SignalStore.settings.isMessageNotificationsInChatSoundsEnabled ||
      ServiceUtil.getAudioManager(context).ringerMode != AudioManager.RINGER_MODE_NORMAL ||
      (System.currentTimeMillis() - lastAudibleNotification) < DefaultMessageNotifier.MIN_AUDIBLE_PERIOD_MILLIS ||
      InChatNotificationSoundSuppressor.isSuppressed
    ) {
      return false
    }

    val uri: Uri = if (reactionRingtone != null) {
      reactionRingtone
    } else if (NotificationChannels.supported()) {
      NotificationChannels.getInstance().getMessageRingtone(recipient) ?: NotificationChannels.getInstance().messageRingtone
    } else {
      recipient.messageRingtone ?: SignalStore.settings.messageNotificationSound
    }

    if (uri == Uri.EMPTY || uri.toString().isEmpty()) {
      Log.d(TAG, "ringtone uri is empty")
      return false
    }

    val ringtone = RingtoneManager.getRingtone(context, uri)

    if (ringtone == null) {
      Log.w(TAG, "ringtone is null")
      return false
    }

    ringtone.audioAttributes = AudioAttributes.Builder()
      .setContentType(AudioAttributes.CONTENT_TYPE_UNKNOWN)
      .setUsage(AudioAttributes.USAGE_NOTIFICATION)
      .build()

    ringtone.play()
    return true
  }

  fun notifyMessageDeliveryFailed(context: Context, recipient: Recipient, thread: ConversationId, visibleThread: ConversationId?, visibleBubbleThread: ConversationId?) {
    if (thread == visibleThread || thread == visibleBubbleThread) {
      notifyInThread(context, recipient, 0)
      return
    }

    val intent: Intent = if (recipient.isDistributionList || thread.groupStoryId != null) {
      Intent(context, MyStoriesActivity::class.java)
    } else {
      ConversationIntents.createBuilderSync(context, recipient.id, thread.threadId)
        .build()
    }.makeUniqueToPreventMerging()

    val builder: NotificationBuilder = NotificationBuilder.create(context)

    builder.apply {
      setSmallIcon(R.drawable.ic_notification)
      setLargeIcon(BitmapFactory.decodeResource(context.resources, R.drawable.symbol_error_triangle_fill_32))
      setContentTitle(context.getString(R.string.MessageNotifier_message_delivery_failed))
      setContentText(context.getString(R.string.MessageNotifier_failed_to_deliver_message))
      setTicker(context.getString(R.string.MessageNotifier_error_delivering_message))
      setContentIntent(NotificationPendingIntentHelper.getActivity(context, 0, intent, PendingIntentFlags.mutable()))
      setAutoCancel(true)
      setAlarms(recipient)
      setChannelId(NotificationChannels.getInstance().FAILURES)
    }

    NotificationManagerCompat.from(context).safelyNotify(recipient, NotificationIds.getNotificationIdForMessageDeliveryFailed(thread), builder.build())
  }

  fun notifyStoryDeliveryFailed(context: Context, recipient: Recipient, thread: ConversationId) {
    val intent = Intent(context, MyStoriesActivity::class.java).makeUniqueToPreventMerging()

    val contentTitle = if (SignalStore.settings.messageNotificationsPrivacy.isDisplayContact) {
      if (recipient.isGroup) {
        context.getString(R.string.MessageNotifier_group_story_title, recipient.getDisplayName(context))
      } else {
        recipient.getDisplayName(context)
      }
    } else {
      context.getString(R.string.SingleRecipientNotificationBuilder_signal)
    }

    val largeIcon = if (SignalStore.settings.messageNotificationsPrivacy.isDisplayContact) {
      if (recipient.isMyStory) {
        Recipient.self().getContactDrawable(context)
      } else {
        recipient.getContactDrawable(context)
      }
    } else {
      FallbackAvatarDrawable(context, FallbackAvatar.forTextOrDefault("Unknown", AvatarColor.UNKNOWN)).circleCrop()
    }.toLargeBitmap(context)

    val builder: NotificationBuilder = NotificationBuilder.create(context)

    builder.apply {
      setSmallIcon(R.drawable.ic_notification)
      setLargeIcon(largeIcon)
      setContentTitle(contentTitle)
      setContentText(String.format("%s %s", EmojiStrings.FAILED_STORY, context.getString(R.string.MessageNotifier_story_delivery_failed)))
      setTicker(context.getString(R.string.MessageNotifier_story_delivery_failed))
      setContentIntent(NotificationPendingIntentHelper.getActivity(context, 0, intent, PendingIntentFlags.mutable()))
      setAutoCancel(true)
      setAlarms(recipient)
      setChannelId(NotificationChannels.getInstance().FAILURES)
    }

    NotificationManagerCompat.from(context).safelyNotify(recipient, NotificationIds.getNotificationIdForMessageDeliveryFailed(thread), builder.build())
  }

  fun notifyProofRequired(context: Context, recipient: Recipient, thread: ConversationId, visibleThread: ConversationId?) {
    if (thread == visibleThread) {
      notifyInThread(context, recipient, 0)
      return
    }

    val intent: Intent = if (recipient.isDistributionList || thread.groupStoryId != null) {
      Intent(context, MyStoriesActivity::class.java)
    } else {
      ConversationIntents.createBuilderSync(context, recipient.id, thread.threadId)
        .build()
    }.makeUniqueToPreventMerging()

    val builder: NotificationBuilder = NotificationBuilder.create(context)

    builder.apply {
      setSmallIcon(R.drawable.ic_notification)
      setLargeIcon(BitmapFactory.decodeResource(context.resources, CoreUiR.drawable.symbol_info_24))
      setContentTitle(context.getString(R.string.MessageNotifier_message_delivery_paused))
      setContentText(context.getString(R.string.MessageNotifier_verify_to_continue_messaging_on_signal))
      setContentIntent(NotificationPendingIntentHelper.getActivity(context, 0, intent, PendingIntentFlags.mutable()))
      setOnlyAlertOnce(true)
      setAutoCancel(true)
      setAlarms(recipient)
      setChannelId(NotificationChannels.getInstance().FAILURES)
    }

    NotificationManagerCompat.from(context).safelyNotify(recipient, NotificationIds.getNotificationIdForMessageDeliveryFailed(thread), builder.build())
  }

  @WorkerThread
  @JvmStatic
  fun notifyToBubbleConversation(context: Context, recipient: Recipient, threadId: Long) {
    val builder: NotificationBuilder = NotificationBuilder.create(context)

    val conversation = NotificationConversation(
      recipient = recipient,
      thread = ConversationId.forConversation(threadId),
      notificationItems = listOf(
        MessageNotification(
          threadRecipient = recipient,
          record = InMemoryMessageRecord.ForceConversationBubble(recipient, threadId)
        )
      )
    )

    val bubbleDecision = if (CollieFlags.androidAuto) {
      ConnectedDeviceNotificationBridge.evaluateConversation(context, conversation)
    } else {
      null
    }

    if (bubbleDecision != null) {
      if (bubbleDecision.suppressCompletely) {
        NotificationActionGuard.retireForConversation(conversation.thread)
        return
      }
      if (bubbleDecision.policyApplied && !bubbleDecision.visibility.showsMessage) {
        NotificationActionGuard.retireForConversation(conversation.thread)
        val reduced = ConnectedDeviceNotificationBridge.buildReducedConversationNotification(
          context = context,
          conversation = conversation,
          decision = bubbleDecision,
          shouldAlert = false
        )
        NotificationManagerCompat.from(context).safelyNotify(recipient, conversation.notificationId, reduced)
        return
      }
    }

    builder.apply {
      setSmallIcon(R.drawable.ic_notification)
      setColor(ContextCompat.getColor(context, R.color.notification_background_ultramarine))
      setCategory(NotificationCompat.CATEGORY_MESSAGE)
      setGroup(DefaultMessageNotifier.NOTIFICATION_GROUP)
      setChannelId(conversation.getChannelId())
      setContentTitle(conversation.getContentTitle(context))
      setLargeIcon(conversation.getContactLargeIcon(context).toLargeBitmap(context))
      addPerson(conversation.recipient)
      setShortcutId(ConversationUtil.getShortcutId(conversation.recipient))
      setLocusId(ConversationUtil.getShortcutId(conversation.recipient))
      setLocalOnly(bubbleDecision?.localOnly ?: false)
      addMessages(conversation)
      setBubbleMetadata(conversation, BubbleUtil.BubbleState.SHOWN)
    }

    Log.d(TAG, "Posting Notification for requested bubble")
    NotificationManagerCompat.from(context).safelyNotify(recipient, conversation.notificationId, builder.build())
  }

  private fun NotificationManagerCompat.safelyNotify(threadRecipient: Recipient?, notificationId: Int, notification: Notification) {
    try {
      notify(notificationId, notification)
      Log.internal().i(TAG, "Posted notification: $notification")
    } catch (e: SecurityException) {
      Log.w(TAG, "Security exception when posting notification, clearing ringtone", e)
      if (threadRecipient != null) {
        SignalExecutors.BOUNDED.execute {
          SignalDatabase.recipients.setMessageRingtone(threadRecipient.id, null)
          NotificationChannels.getInstance().updateMessageRingtone(threadRecipient, null)
        }
      }
    } catch (runtimeException: RuntimeException) {
      if (runtimeException.cause is TransactionTooLargeException) {
        Log.e(TAG, "Transaction too large", runtimeException)
      } else {
        throw runtimeException
      }
    }
  }
}
