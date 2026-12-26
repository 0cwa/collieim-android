package org.thoughtcrime.securesms.notifications;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;

import androidx.annotation.NonNull;

import java.util.stream.Collectors;

import org.signal.core.models.recipients.RecipientId;
import org.signal.core.util.concurrent.SignalExecutors;
import org.signal.core.util.logging.Log;
import org.thoughtcrime.securesms.ScreenLockController;
import org.thoughtcrime.securesms.database.CallTable;
import org.thoughtcrime.securesms.database.MessageTable.ExpirationInfo;
import org.thoughtcrime.securesms.database.MessageTable.MarkedMessageInfo;
import org.thoughtcrime.securesms.database.MessageTable.SyncMessageId;
import org.thoughtcrime.securesms.database.SignalDatabase;
import org.thoughtcrime.securesms.dependencies.AppDependencies;
import org.thoughtcrime.securesms.flags.CollieFlags;
import org.thoughtcrime.securesms.jobs.CallLogEventSendJob;
import org.thoughtcrime.securesms.jobs.MultiDeviceReadUpdateJob;
import org.thoughtcrime.securesms.jobs.SendReadReceiptJob;
import org.thoughtcrime.securesms.keyvalue.AndroidAutoValues;
import org.thoughtcrime.securesms.notifications.connected.ActionExecutionDecision;
import org.thoughtcrime.securesms.notifications.connected.ConnectedDeviceNotificationBridge;
import org.thoughtcrime.securesms.notifications.connected.ConversationExposureDecision;
import org.thoughtcrime.securesms.notifications.connected.NotificationActionGuard;
import org.thoughtcrime.securesms.notifications.connected.NotificationActionKind;
import org.thoughtcrime.securesms.notifications.v2.ConversationId;
import org.thoughtcrime.securesms.recipients.Recipient;
import org.thoughtcrime.securesms.service.ExportedBroadcastReceiver;
import org.thoughtcrime.securesms.service.KeyCachingService;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;

public class MarkReadReceiver extends ExportedBroadcastReceiver {

  private static final String TAG                   = Log.tag(MarkReadReceiver.class);
  public static final  String CLEAR_ACTION          = "org.thoughtcrime.securesms.notifications.CLEAR";
  public static final  String THREADS_EXTRA         = "threads";
  public static final  String NOTIFICATION_ID_EXTRA = "notification_id";

  @SuppressLint("StaticFieldLeak")
  @Override
  public void onReceiveUnlock(final Context context, Intent intent) {
    if (!CLEAR_ACTION.equals(intent.getAction()))
      return;

    final ArrayList<ConversationId> threads = intent.getParcelableArrayListExtra(THREADS_EXTRA);
    final String actionToken = intent.getStringExtra(ConnectedDeviceNotificationBridge.EXTRA_ACTION_TOKEN);

    if (CollieFlags.INSTANCE.getAndroidAuto() &&
        (NotificationActionGuard.isAccountRevoked() || ScreenLockController.getLockScreenAtStart())) {
      Log.w(TAG, "Rejecting mark-as-read action because account is revoked or screen-locked.");
      return;
    }

    if (threads != null) {
      MessageNotifier notifier = AppDependencies.getMessageNotifier();
      int notificationId = intent.getIntExtra(NOTIFICATION_ID_EXTRA, -1);

      PendingResult finisher = goAsync();
      SignalExecutors.BOUNDED.execute(() -> {
        try {
          if (CollieFlags.INSTANCE.getAndroidAuto()) {
            NotificationActionGuard.ActionGrant grant = NotificationActionGuard.peekGrant(actionToken);
            if (grant == null) {
              Log.w(TAG, "Rejected stale or unknown mark-as-read action token.");
              AppDependencies.getMessageNotifier().updateNotification(context);
              return;
            }

            List<MarkedMessageInfo> syncSafeMessages = new LinkedList<>();
            List<MarkedMessageInfo> localOnlyReadMessages = new LinkedList<>();
            List<ConversationId> processedThreads = new ArrayList<>();

            for (ConversationId thread : threads) {
              if (thread.getGroupStoryId() != null) {
                Log.w(TAG, "Skipping mark-as-read for group story conversation; bounded story read is unsupported.");
                continue;
              }

              Recipient recipient = SignalDatabase.threads().getRecipientForThreadId(thread.getThreadId());
              if (recipient == null) continue;

              List<Long> offeredIds = grant.getConversationsToMessageIds().get(thread);
              if (offeredIds == null || offeredIds.isEmpty()) continue;

              ConversationExposureDecision currentDecision = ConnectedDeviceNotificationBridge.evaluateThreadForAction(
                  context, thread, recipient, offeredIds);

              // Re-read lock state, account identity, and policy revision right at each write boundary.
              ActionExecutionDecision guardDecision = NotificationActionGuard.validateAndConsume(
                  actionToken,
                  NotificationActionKind.MARK_READ,
                  thread,
                  KeyCachingService.isLocked(),
                  ScreenLockController.getLockScreenAtStart(),
                  currentDecision,
                  AndroidAutoValues.getPolicyRevision(),
                  AndroidAutoValues.currentAccountIdentity());

              if (guardDecision instanceof ActionExecutionDecision.Allow) {
                List<Long> allowedIds = ((ActionExecutionDecision.Allow) guardDecision).getAllowedMessageIds();
                notifier.removeStickyThread(thread);
                Log.i(TAG, "Marking bounded subset as read for thread " + thread.getThreadId() + " (" + allowedIds.size() + " messages)");
                List<MarkedMessageInfo> messageIds = SignalDatabase.threads().setReadByMessageIds(
                    thread.getThreadId(),
                    allowedIds,
                    grant.getClearReactionsAndVotes());
                long maxReceived = messageIds.stream().mapToLong(MarkedMessageInfo::getDateReceived).max().orElse(-1L);
                boolean hasOlderExcluded = maxReceived >= 0L &&
                    SignalDatabase.messages().hasUnreadExcludedMessageThrough(thread.getThreadId(), maxReceived, allowedIds);
                if (hasOlderExcluded) {
                  Log.i(TAG, "Skipping linked-device read sync for thread " + thread.getThreadId() + " to avoid widening across older excluded messages.");
                  localOnlyReadMessages.addAll(messageIds);
                } else {
                  syncSafeMessages.addAll(messageIds);
                }
                processedThreads.add(thread);
              } else {
                Log.w(TAG, "Rejected mark-as-read for thread " + thread.getThreadId() + ": " + ((ActionExecutionDecision.Reject) guardDecision).getReason());
              }
            }

            NotificationActionGuard.consumeGrant(actionToken);
            if (!processedThreads.isEmpty()) {
              NotificationCancellationHelper.cancel(context, notificationId);
              process(syncSafeMessages, true);
              process(localOnlyReadMessages, false);
              processCallEvents(processedThreads, System.currentTimeMillis());
            }
            AppDependencies.getMessageNotifier().updateNotification(context);
            return;
          }

          for (ConversationId thread : threads) {
            notifier.removeStickyThread(thread);
          }

          NotificationCancellationHelper.cancel(context, notificationId);

          List<MarkedMessageInfo> messageIdsCollection = new LinkedList<>();

          for (ConversationId thread : threads) {
            Log.i(TAG, "Marking as read: " + thread);
            List<MarkedMessageInfo> messageIds = SignalDatabase.threads().setRead(thread);
            messageIdsCollection.addAll(messageIds);
          }

          process(messageIdsCollection);
          processCallEvents(threads, System.currentTimeMillis());

          AppDependencies.getMessageNotifier().updateNotification(context);
        } finally {
          finisher.finish();
        }
      });
    }
  }

  public static void process(@NonNull List<MarkedMessageInfo> markedReadMessages) {
    process(markedReadMessages, true);
  }

  public static void process(@NonNull List<MarkedMessageInfo> markedReadMessages, boolean enqueueLinkedDeviceSync) {
    if (markedReadMessages.isEmpty()) return;

    List<SyncMessageId>  syncMessageIds = markedReadMessages.stream()
                                                            .map(MarkedMessageInfo::getSyncMessageId)
                                                            .collect(Collectors.toList());
    List<ExpirationInfo> expirationInfo = markedReadMessages.stream()
                                                            .map(MarkedMessageInfo::getExpirationInfo)
                                                            .filter(info -> info.getExpiresIn() > 0 && info.getExpireStarted() <= 0)
                                                            .collect(Collectors.toList());

    scheduleDeletion(expirationInfo);

    if (enqueueLinkedDeviceSync) {
      MultiDeviceReadUpdateJob.enqueue(syncMessageIds);
    }

    Map<Long, List<MarkedMessageInfo>> threadToInfo = markedReadMessages.stream()
                                                                        .collect(Collectors.groupingBy(MarkedMessageInfo::getThreadId));

    threadToInfo.entrySet().stream().forEach(threadToInfoEntry -> {
      Map<RecipientId, List<MarkedMessageInfo>> recipientIdToInfo = threadToInfoEntry.getValue().stream()
                                                                                     .map(info -> info)
                                                                                     .collect(Collectors.groupingBy(info -> info.getSyncMessageId().getRecipientId()));

      recipientIdToInfo.entrySet().stream().forEach(entry -> {
        long                    threadId    = threadToInfoEntry.getKey();
        RecipientId             recipientId = entry.getKey();
        List<MarkedMessageInfo> infos       = entry.getValue();

        SendReadReceiptJob.enqueue(threadId, recipientId, infos);
      });
    });
  }

  public static void processCallEvents(@NonNull List<ConversationId> threads, long timestamp) {
    List<RecipientId> peers = SignalDatabase.threads().getRecipientIdsForThreadIds(threads.stream()
                                                                                          .filter(it -> it.getGroupStoryId() == null)
                                                                                          .map(ConversationId::getThreadId)
                                                                                          .collect(Collectors.toList()));

    for (RecipientId peer : peers) {
      CallTable.Call lastCallInThread = SignalDatabase.calls().markAllCallEventsWithPeerBeforeTimestampRead(peer, timestamp, System.currentTimeMillis());
      if (lastCallInThread != null) {
        AppDependencies.getJobManager().add(CallLogEventSendJob.forMarkedAsReadInConversation(lastCallInThread));
      }
    }
  }

  private static void scheduleDeletion(@NonNull List<ExpirationInfo> expirationInfo) {
    if (expirationInfo.size() > 0) {
      long now = System.currentTimeMillis();
      SignalDatabase.messages().markExpireStarted(expirationInfo.stream().map(info -> new kotlin.Pair<>(info.getId(), now)).collect(Collectors.toList()));

      AppDependencies.getExpiringMessageManager()
                     .scheduleDeletion(expirationInfo.stream().map(info -> info.copy(info.getId(), info.getExpiresIn(), now, info.isMms())).collect(Collectors.toList()));
    }
  }
}
