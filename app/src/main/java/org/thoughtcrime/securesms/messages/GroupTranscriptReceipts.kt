/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messages

import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.orNull
import org.thoughtcrime.securesms.database.GroupReceiptTable
import org.thoughtcrime.securesms.database.MessageTable.SyncMessageId
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.MessageSourceKind
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.groupId
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.isMediaMessage
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.serviceIdsToUnidentifiedStatus
import org.thoughtcrime.securesms.recipients.Recipient
import org.whispersystems.signalservice.api.crypto.EnvelopeMetadata
import org.whispersystems.signalservice.internal.push.SyncMessage.Sent

/**
 * A lost sync response can cause a full transcript to arrive again with more recipients.
 * Consume duplicates and receipt-only updates here. A first full transcript still needs normal insertion.
 */
internal fun mergeRetriedGroupTranscript(sent: Sent, sender: Recipient, metadata: EnvelopeMetadata): Boolean {
  val edit = sent.editMessage
  val data = edit?.dataMessage ?: sent.message ?: return false
  val groupId = data.groupV2?.groupId ?: return false
  val updateOnly = sent.isRecipientUpdate == true && edit == null
  if (!updateOnly && edit == null && data.body.isNullOrEmpty() && !data.isMediaMessage && data.isViewOnce != true) return false
  if (!sender.isSelf) return updateOnly
  val timestamp = sent.timestamp ?: return updateOnly

  val group = SignalDatabase.recipients.getByGroupId(groupId).orNull() ?: return updateOnly
  val thread = SignalDatabase.threads.getThreadIdFor(group) ?: return updateOnly
  val messages = SignalDatabase.messages
  return SignalDatabase.runInTransaction {
    val id = messages.getMessageIdOrNull(SyncMessageId(sender.id, timestamp), thread) ?: return@runInTransaction updateOnly
    if (sender.serviceId.orNull() != metadata.sourceServiceId || (data.timestamp != null && data.timestamp != timestamp)) return@runInTransaction true
    val record = messages.getMessageRecordOrNull(id) as? MmsMessageRecord ?: return@runInTransaction true
    if (!record.isOutgoing || !record.isSent || record.toRecipient.id != group || record.isRemoteDelete || record.isUpdate || record.storyType.isStory ||
      record.sourceKind != MessageSourceKind.SYNCED_SENT_TRANSCRIPT || record.verifiedSourceDeviceId != metadata.sourceDeviceId
    ) return@runInTransaction true

    if (edit != null) {
      val original = record.originalMessageId ?: return@runInTransaction true
      val target = edit.targetSentTimestamp ?: return@runInTransaction true
      if (messages.getPreviousRevisionId(id, original.id) != messages.getMessageIdOrNull(SyncMessageId(sender.id, target), thread)) return@runInTransaction true
    } else if (!updateOnly && record.isEditMessage) {
      return@runInTransaction true
    }

    // Never redirect an older revision to the current tip, or clear evidence missing from a retry.
    val receipts = SignalDatabase.groupReceipts
    val existing = receipts.getGroupReceiptInfo(id).associateBy { it.recipientId }
    val members by lazy { SignalDatabase.groups.getGroup(groupId).orNull()?.members.orEmpty().toSet() }
    val missing = mutableSetOf<RecipientId>()
    val unidentified = mutableSetOf<RecipientId>()
    for ((serviceId, sealed) in sent.serviceIdsToUnidentifiedStatus) {
      val recipient = SignalDatabase.recipients.getByServiceId(serviceId).orNull() ?: continue
      if (recipient == sender.id) continue
      val prior = existing[recipient]
      if (prior == null) {
        if (recipient !in members) continue
        missing += recipient
      } else if (prior.status == GroupReceiptTable.STATUS_UNKNOWN) {
        receipts.update(recipient, id, GroupReceiptTable.STATUS_UNDELIVERED, timestamp)
      }
      if (sealed && prior?.isUnidentified != true) unidentified += recipient
    }
    if (missing.isNotEmpty()) receipts.insert(missing, id, GroupReceiptTable.STATUS_UNDELIVERED, timestamp)
    if (unidentified.isNotEmpty()) receipts.setUnidentified(unidentified.map { it to true }, id)
    true
  }
}
