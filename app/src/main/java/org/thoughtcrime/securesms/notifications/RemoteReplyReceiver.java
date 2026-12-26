/*
 * Copyright (C) 2016 Open Whisper Systems
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.thoughtcrime.securesms.notifications;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import androidx.core.app.RemoteInput;

import org.signal.core.models.recipients.RecipientId;
import org.signal.core.util.concurrent.SignalExecutors;
import org.signal.core.util.logging.Log;
import org.thoughtcrime.securesms.ScreenLockController;
import org.thoughtcrime.securesms.database.MessageTable.MarkedMessageInfo;
import org.thoughtcrime.securesms.database.SignalDatabase;
import org.thoughtcrime.securesms.database.model.ParentStoryId;
import org.thoughtcrime.securesms.dependencies.AppDependencies;
import org.thoughtcrime.securesms.flags.CollieFlags;
import org.thoughtcrime.securesms.keyvalue.AndroidAutoValues;
import org.thoughtcrime.securesms.mms.OutgoingMessage;
import org.thoughtcrime.securesms.mms.SlideDeck;
import org.thoughtcrime.securesms.notifications.connected.ActionExecutionDecision;
import org.thoughtcrime.securesms.notifications.connected.ConnectedDeviceNotificationBridge;
import org.thoughtcrime.securesms.notifications.connected.ConversationExposureDecision;
import org.thoughtcrime.securesms.notifications.connected.NotificationActionGuard;
import org.thoughtcrime.securesms.notifications.connected.NotificationActionKind;
import org.thoughtcrime.securesms.notifications.v2.ConversationId;
import org.thoughtcrime.securesms.notifications.v2.DefaultMessageNotifier;
import org.thoughtcrime.securesms.recipients.Recipient;
import org.thoughtcrime.securesms.service.ExportedBroadcastReceiver;
import org.thoughtcrime.securesms.service.KeyCachingService;
import org.thoughtcrime.securesms.sms.MessageSender;
import org.thoughtcrime.securesms.util.MessageUtil;

import java.util.Collections;
import java.util.List;

/**
 * Get the response text from the Wearable Device and sends an message as a reply
 */
public class RemoteReplyReceiver extends ExportedBroadcastReceiver {

  private static final String TAG = Log.tag(RemoteReplyReceiver.class);

  public static final String REPLY_ACTION         = "org.thoughtcrime.securesms.notifications.WEAR_REPLY";
  public static final String RECIPIENT_EXTRA      = "recipient_extra";
  public static final String REPLY_METHOD         = "reply_method";
  public static final String EARLIEST_TIMESTAMP   = "earliest_timestamp";
  public static final String GROUP_STORY_ID_EXTRA = "group_story_id_extra";

  @SuppressLint("StaticFieldLeak")
  @Override
  public void onReceiveUnlock(final Context context, Intent intent) {
    if (!REPLY_ACTION.equals(intent.getAction())) return;

    Bundle remoteInput = RemoteInput.getResultsFromIntent(intent);

    if (remoteInput == null) return;

    final RecipientId  recipientId  = intent.getParcelableExtra(RECIPIENT_EXTRA);
    final ReplyMethod  replyMethod  = (ReplyMethod) intent.getSerializableExtra(REPLY_METHOD);
    final CharSequence responseText = remoteInput.getCharSequence(DefaultMessageNotifier.EXTRA_REMOTE_REPLY);
    final long         groupStoryId = intent.getLongExtra(GROUP_STORY_ID_EXTRA, Long.MIN_VALUE);
    final String       actionToken  = intent.getStringExtra(ConnectedDeviceNotificationBridge.EXTRA_ACTION_TOKEN);

    if (recipientId == null) throw new AssertionError("No recipientId specified");
    if (replyMethod == null) throw new AssertionError("No reply method specified");

    if (CollieFlags.INSTANCE.getAndroidAuto() &&
        (NotificationActionGuard.isAccountRevoked() || ScreenLockController.getLockScreenAtStart())) {
      Log.w(TAG, "Rejecting notification reply because account is revoked or screen-locked.");
      return;
    }

    if (responseText != null) {
      PendingResult finisher = goAsync();

      SignalExecutors.BOUNDED.execute(() -> {
        try {
          long threadId;

          Recipient recipient = Recipient.resolved(recipientId);
          ConversationId targetConversationId = null;
          List<Long> offeredIds = Collections.emptyList();
          boolean clearReactionsAndVotes = false;

          if (CollieFlags.INSTANCE.getAndroidAuto()) {
            Long existingThreadId = SignalDatabase.threads().getThreadIdFor(recipientId);
            if (existingThreadId == null) {
              Log.w(TAG, "Rejecting notification reply for unknown thread.");
              return;
            }
            targetConversationId = new ConversationId(existingThreadId, groupStoryId != Long.MIN_VALUE ? groupStoryId : null);

            NotificationActionGuard.ActionGrant grant = NotificationActionGuard.peekGrant(actionToken);
            if (grant != null && grant.getConversationsToMessageIds().containsKey(targetConversationId)) {
              offeredIds = grant.getConversationsToMessageIds().get(targetConversationId);
              clearReactionsAndVotes = grant.getClearReactionsAndVotes();
            }

            ConversationExposureDecision preflightDecision = ConnectedDeviceNotificationBridge.evaluateThreadForAction(
                context, targetConversationId, recipient, offeredIds);

            ActionExecutionDecision preflightGuard = NotificationActionGuard.validateWithoutConsuming(
                actionToken,
                NotificationActionKind.REPLY,
                targetConversationId,
                KeyCachingService.isLocked(),
                ScreenLockController.getLockScreenAtStart(),
                preflightDecision,
                AndroidAutoValues.getPolicyRevision(),
                AndroidAutoValues.currentAccountIdentity());

            if (preflightGuard instanceof ActionExecutionDecision.Reject) {
              ActionExecutionDecision.Reject reject = (ActionExecutionDecision.Reject) preflightGuard;
              Log.w(TAG, "Rejected stale or disallowed notification reply (preflight): " + reject.getReason());
              AppDependencies.getMessageNotifier().updateNotification(context);
              return;
            }
          }

          String                  body          = responseText.toString();
          ParentStoryId           parentStoryId = groupStoryId != Long.MIN_VALUE ? ParentStoryId.deserialize(groupStoryId) : null;
          MessageUtil.SplitResult splitMessage  = MessageUtil.getSplitMessage(context, body);
          SlideDeck               slideDeck     = null;

          if (splitMessage.getTextSlide().isPresent()) {
            slideDeck = new SlideDeck();
            slideDeck.addSlide(splitMessage.getTextSlide().get());
          }

          List<Long> boundedReadIds = null;
          long writeBoundaryRevision = -1L;
          String writeBoundaryAccount = null;
          if (CollieFlags.INSTANCE.getAndroidAuto() && targetConversationId != null) {
            // Re-validate lock state, account identity, revocation, and policy revision right at the write boundary.
            writeBoundaryRevision = AndroidAutoValues.getPolicyRevision();
            writeBoundaryAccount = AndroidAutoValues.currentAccountIdentity();
            ConversationExposureDecision writeBoundaryDecision = ConnectedDeviceNotificationBridge.evaluateThreadForAction(
                context, targetConversationId, recipient, offeredIds);

            ActionExecutionDecision writeBoundaryGuard = NotificationActionGuard.validateAndConsume(
                actionToken,
                NotificationActionKind.REPLY,
                targetConversationId,
                KeyCachingService.isLocked(),
                ScreenLockController.getLockScreenAtStart(),
                writeBoundaryDecision,
                writeBoundaryRevision,
                writeBoundaryAccount);

            if (writeBoundaryGuard instanceof ActionExecutionDecision.Reject) {
              ActionExecutionDecision.Reject reject = (ActionExecutionDecision.Reject) writeBoundaryGuard;
              Log.w(TAG, "Rejected notification reply at write boundary: " + reject.getReason());
              AppDependencies.getMessageNotifier().updateNotification(context);
              return;
            }
            boundedReadIds = ((ActionExecutionDecision.Allow) writeBoundaryGuard).getAllowedMessageIds();
          }

          switch (replyMethod) {
            case SecureMessage:
            case GroupMessage: {
              OutgoingMessage reply = OutgoingMessage.quickReply(recipient,
                                                                 slideDeck,
                                                                 splitMessage.getBody(),
                                                                 parentStoryId);

              threadId = MessageSender.send(context, reply, -1, MessageSender.SendType.SIGNAL, null, null);
              break;
            }
            default:
              throw new AssertionError("Unknown Reply method");
          }

          AppDependencies.getMessageNotifier()
                         .addStickyThread(new ConversationId(threadId, groupStoryId != Long.MIN_VALUE ? groupStoryId : null),
                                                  intent.getLongExtra(EARLIEST_TIMESTAMP, System.currentTimeMillis()));

          if (CollieFlags.INSTANCE.getAndroidAuto()) {
            boolean postSendStateValid = !KeyCachingService.isLocked() &&
                !ScreenLockController.getLockScreenAtStart() &&
                !NotificationActionGuard.isAccountRevoked() &&
                writeBoundaryAccount != null &&
                writeBoundaryAccount.equals(AndroidAutoValues.currentAccountIdentity()) &&
                AndroidAutoValues.getPolicyRevision() == writeBoundaryRevision;

            if (postSendStateValid && groupStoryId == Long.MIN_VALUE && boundedReadIds != null && !boundedReadIds.isEmpty()) {
              List<MarkedMessageInfo> messageIds = SignalDatabase.threads().setReadByMessageIds(
                  threadId,
                  boundedReadIds,
                  false);
              long maxReceived = messageIds.stream().mapToLong(MarkedMessageInfo::getDateReceived).max().orElse(-1L);
              boolean hasOlderExcluded = maxReceived >= 0L &&
                  SignalDatabase.messages().hasUnreadExcludedMessageThrough(threadId, maxReceived, boundedReadIds);
              AppDependencies.getMessageNotifier().updateNotification(context);
              MarkReadReceiver.process(messageIds, !hasOlderExcluded);
            } else {
              if (!postSendStateValid) {
                Log.w(TAG, "Skipping post-send read update because lock, account, or policy changed during send.");
              }
              AppDependencies.getMessageNotifier().updateNotification(context);
            }
          } else {
            List<MarkedMessageInfo> messageIds = SignalDatabase.threads().setRead(threadId);
            AppDependencies.getMessageNotifier().updateNotification(context);
            MarkReadReceiver.process(messageIds);
          }

          Log.i(TAG, "Enqueued a reply for thread " + threadId + ".");
        } finally {
          finisher.finish();
        }
      });
    }
  }
}
