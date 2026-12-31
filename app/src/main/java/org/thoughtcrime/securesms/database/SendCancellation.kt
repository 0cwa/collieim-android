/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import androidx.annotation.WorkerThread
import org.signal.core.models.database.AttachmentId
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.database.MessageTable.Companion.DATE_SENT
import org.thoughtcrime.securesms.database.MessageTable.Companion.ID
import org.thoughtcrime.securesms.database.MessageTable.Companion.LATEST_REVISION_ID
import org.thoughtcrime.securesms.database.MessageTable.Companion.MESSAGE_EXTRAS
import org.thoughtcrime.securesms.database.MessageTable.Companion.QUOTE_AUTHOR
import org.thoughtcrime.securesms.database.MessageTable.Companion.QUOTE_ID
import org.thoughtcrime.securesms.database.MessageTable.Companion.STARRED
import org.thoughtcrime.securesms.database.MessageTable.Companion.TABLE_NAME
import org.thoughtcrime.securesms.database.MessageTable.Companion.THREAD_ID
import org.thoughtcrime.securesms.database.model.MessageId
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.database.model.MessageSourceKind
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.database.model.databaseprotos.MessageExtras
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobs.AttachmentCopyJob
import org.thoughtcrime.securesms.ratelimit.RateLimitUtil
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.util.hasGiftBadge
import org.whispersystems.signalservice.api.SignalServiceMessageSender.GroupSyncBuilder
import org.whispersystems.signalservice.api.SignalServiceMessageSender.SendEvents
import org.whispersystems.signalservice.api.messages.SendMessageResult
import org.whispersystems.signalservice.api.push.SignalServiceAddress
import org.whispersystems.signalservice.internal.push.Content
import java.io.IOException
import java.util.Optional

/** The message row, not the lifetime of a particular job or process, owns the dispatch decision. */
object SendCancellation {
  // Zero includes jobs from older installations. Never assume they haven't attempted a send.
  internal const val QUEUED = 1
  private const val DISPATCHED = 2
  private const val PARTIAL = 3
  private const val ACCEPTED = 4
  // Keep the retry veto when a transport callback arrives after cancellation.
  private const val STOPPED = 8

  enum class Outcome { CANCELED, RECEIVED, SOME_RECIPIENTS, UNCERTAIN, CHANGED }

  /** Keep a stable anchor while the composer is open. Insertion resolves the actual tip under the edit transaction. */
  fun editAnchor(record: MessageRecord): MessageId {
    if (eligible(record)) record.originalMessageId?.let { return it }
    return MessageId(record.id)
  }

  fun eligible(record: MessageRecord): Boolean {
    return CollieFlags.cancelSending && record is MmsMessageRecord && record.isOutgoing && record.isPending &&
      (record.messageExtras?.collieSendState ?: 0) != 0 && record.isPush && record.fromRecipient.isSelf && record.sourceKind != MessageSourceKind.SYNCED_SENT_TRANSCRIPT &&
      record.latestRevisionId == null && record.scheduledDate == -1L && !record.storyType.isStory &&
      !record.isUpdate && !record.isRemoteDelete && !record.isPendingAdminDelete && !record.hasGiftBadge() &&
      !record.isPaymentNotification && !record.isPaymentTombstone
  }

  private fun extras(id: Long, timestamp: Long? = null): MessageExtras? {
    return SignalDatabase.readableDatabase.query("SELECT $MESSAGE_EXTRAS, $DATE_SENT FROM $TABLE_NAME WHERE $ID = ?", arrayOf(id)).use {
      if (!it.moveToFirst() || (timestamp != null && it.getLong(1) != timestamp)) return null
      if (it.isNull(0)) MessageExtras() else MessageExtras.ADAPTER.decode(it.getBlob(0))
    }
  }

  private fun writeState(id: Long, extras: MessageExtras, state: Int) {
    val updated = extras.copy(collieSendState = state)
    SignalDatabase.writableDatabase.execSQL("UPDATE $TABLE_NAME SET $MESSAGE_EXTRAS = ? WHERE $ID = ?", arrayOf(updated.encode(), id))
  }

  private fun updateState(id: Long, timestamp: Long? = null, transform: (Int) -> Int): Int? {
    return SignalDatabase.runInTransaction {
      val extras = extras(id, timestamp) ?: return@runInTransaction null
      val state = transform(extras.collieSendState)
      if (state != extras.collieSendState) writeState(id, extras, state)
      state
    }
  }

  /** Missing rows include confirmed cancellations. Re-check even when a job has already loaded its payload. */
  @JvmStatic
  fun stopped(id: Long): Boolean = CollieFlags.cancelSending && ((extras(id)?.collieSendState ?: STOPPED) and STOPPED) != 0

  // Other logged payloads (for example reactions) can reference the same row with their own timestamp.
  fun trackedResendId(id: Long, timestamp: Long): Long {
    if (!CollieFlags.cancelSending || id == 0L) return 0
    return if ((extras(id, timestamp)?.collieSendState ?: 0) != 0) id else 0
  }

  fun stoppedResend(id: Long, timestamp: Long): Boolean {
    if (!CollieFlags.cancelSending || id == 0L) return false
    // A linked job still owns its payload after local deletion. Never send without its original row.
    val state = extras(id, timestamp)?.collieSendState ?: return true
    return state and STOPPED != 0
  }

  @JvmStatic
  fun runUnlessStopped(id: Long, attempt: () -> Job.Result): Job.Result {
    if (stopped(id)) return Job.Result.success()
    val result = attempt()
    return finishAttempt(id, result)
  }

  fun finishAttempt(id: Long, result: Job.Result): Job.Result {
    // A row removed between the initial check and payload lookup yields ordinary failure. Preserve fatal errors.
    return if ((result.isRetry || result === Job.Result.failure()) && stopped(id)) Job.Result.success() else result
  }

  /** The legacy service also returns local success when there were no devices to send to. */
  @JvmStatic
  fun hasServerResponse(result: SendMessageResult): Boolean = CollieFlags.cancelSending && !result.success?.devices.isNullOrEmpty()

  @JvmStatic
  fun onAdded(id: Long) {
    if (!CollieFlags.cancelSending) {
      SignalDatabase.messages.markAsSending(id)
      return
    }
    SignalDatabase.runInTransaction {
      if (!stopped(id)) SignalDatabase.messages.markAsSending(id)
    }
  }

  @JvmStatic
  fun beginDispatch(id: Long): Boolean {
    if (!CollieFlags.cancelSending) return true
    val state = updateState(id) { if (it == QUEUED) DISPATCHED else it } ?: return false
    return state and STOPPED == 0
  }

  class Stopped : IOException()

  fun beforeSend(id: Long): (() -> Unit)? {
    if (!CollieFlags.cancelSending) return null
    return { if (!beginDispatch(id)) throw Stopped() }
  }

  /** Record actual primary success before any linked-device sync which can itself fail. */
  @JvmStatic
  fun accepted(id: Long) {
    if (!CollieFlags.cancelSending) return
    val state = updateState(id) {
      if ((it and STOPPED.inv()) in DISPATCHED..PARTIAL) (it and STOPPED) or ACCEPTED else it
    }
    if (state == (STOPPED or ACCEPTED)) AppDependencies.databaseObserver.notifyMessageUpdateObservers(MessageId(id))
  }

  @WorkerThread
  fun confirmation(id: Long): Outcome? {
    if (!CollieFlags.cancelSending) return null
    return when (extras(id)?.collieSendState?.and(STOPPED.inv())) {
      ACCEPTED -> Outcome.RECEIVED
      PARTIAL -> Outcome.SOME_RECIPIENTS
      else -> null
    }
  }

  /** Both sender-key batches and individual fanout callbacks arrive before the linked-device sync. */
  @JvmStatic
  fun groupSuccess(id: Long, timestamp: Long, targets: List<Recipient>, confirmed: Collection<RecipientId>) {
    if (!CollieFlags.cancelSending || confirmed.isEmpty()) return
    val eligible = targets.mapTo(mutableSetOf()) { it.id.toLong() }
    val changed = SignalDatabase.runInTransaction {
      val old = extras(id, timestamp) ?: return@runInTransaction false
      if ((old.collieSendState and STOPPED.inv()) !in DISPATCHED..PARTIAL) return@runInTransaction false
      val accepted = old.collieGroupAccepted.toMutableSet()
      val expected = maxOf(old.collieGroupTargetCount, (eligible + accepted).size)
      accepted.addAll(confirmed.map { it.toLong() }.filter { it in eligible })
      if (accepted.size == old.collieGroupAccepted.size) return@runInTransaction false
      val complete = accepted.size == expected
      val updated = old.copy(
        collieGroupAccepted = accepted.toList(),
        collieGroupTargetCount = if (complete) 0 else expected
      )
      writeState(id, updated, (old.collieSendState and STOPPED) or (if (complete) ACCEPTED else PARTIAL))
      old.collieSendState and STOPPED != 0
    }
    if (changed) AppDependencies.databaseObserver.notifyMessageUpdateObservers(MessageId(id))
  }

  /** A sender-key transcript may succeed before fanout fails. Only an actual sync response establishes it. */
  abstract class GroupSyncEvents(@JvmField protected val messageId: Long) : SendEvents {
    override fun onGroupSyncResult(timestamp: Long, result: SendMessageResult) {
      if (!hasServerResponse(result)) return
      SignalDatabase.runInTransaction {
        val old = extras(messageId, timestamp) ?: return@runInTransaction
        if (old.collieSendState != 0 && !old.collieGroupSynced) {
          writeState(messageId, old.copy(collieGroupSynced = true), old.collieSendState)
        }
      }
    }

    @JvmSuppressWildcards
    override fun createGroupSync(content: Content, timestamp: Long, results: List<SendMessageResult>, isRecipientUpdate: Boolean, builder: GroupSyncBuilder): Content {
      val state = if (CollieFlags.cancelSending) extras(messageId, timestamp) else null
      if (state == null || state.collieSendState == 0) return builder.build(content, results, isRecipientUpdate)

      // An edit wrapper would reapply the edit before Android checks isRecipientUpdate.
      // Route the receipt update through its group data message, keeping the revision timestamp.
      val update = state.collieGroupSynced || (isRecipientUpdate && SignalDatabase.messages.getMessageRecordOrNull(messageId)?.isSent == true)
      val edit = content.editMessage?.dataMessage
      val payload = if (update && edit?.groupV2 != null) Content(dataMessage = edit) else content
      return builder.build(payload, groupSyncResults(state.collieGroupAccepted, results), update)
    }
  }

  /** Only the linked-device transcript sees earlier successes. Transport and the send log get real results. */
  private fun groupSyncResults(prior: List<Long>, results: List<SendMessageResult>): List<SendMessageResult> {
    if (prior.isEmpty()) return results
    val included = results.filter { it.isSuccess }.mapTo(mutableSetOf()) { it.address.serviceId }
    val additional = prior.mapNotNull { recipient ->
      val serviceId = Recipient.resolved(RecipientId.from(recipient)).serviceId.orElse(null) ?: return@mapNotNull null
      if (!included.add(serviceId)) return@mapNotNull null
      SendMessageResult.success(SignalServiceAddress(serviceId), emptyList(), false, true, -1, Optional.empty())
    }
    return results + additional
  }

  @JvmStatic
  fun groupSendFinished(id: Long) {
    if (!CollieFlags.cancelSending) return
    SignalDatabase.runInTransaction {
      val old = extras(id) ?: return@runInTransaction
      if ((old.collieGroupSynced || old.collieGroupAccepted.isNotEmpty()) && (old.collieSendState and STOPPED.inv()) == ACCEPTED) {
        writeState(id, old.copy(collieGroupAccepted = emptyList(), collieGroupSynced = false), old.collieSendState)
      }
    }
  }

  /** A retry with no primary targets still goes through the upstream sync-only group path. */
  @JvmStatic
  fun confirmedGroupRecipients(id: Long, targets: List<Recipient>): Set<RecipientId> {
    if (!CollieFlags.cancelSending) return emptySet()
    val current = extras(id) ?: return emptySet()
    return if ((current.collieSendState and STOPPED.inv()) == ACCEPTED) {
      targets.mapTo(mutableSetOf()) { it.id }
    } else {
      current.collieGroupAccepted.mapTo(mutableSetOf()) { RecipientId.from(it) }
    }
  }

  /** Only a new, explicit user resend can re-open an uncertain send. */
  @JvmStatic
  fun resume(id: Long) {
    if (!CollieFlags.cancelSending) return
    updateState(id) { it and STOPPED.inv() }
  }

  @WorkerThread
  fun cancel(selected: MessageRecord, replacement: DraftTable.Drafts? = null): Outcome {
    if (!eligible(selected)) return Outcome.CHANGED
    val id = selected.id
    // Never enter JobManager under the message transaction. Shared upload sources must outlive this row.
    val copies = copySources()
    val manager = AppDependencies.jobManager
    val candidates = manager.findMinimalJobs { it.factoryKey in RateLimitUtil.SEND_JOB_KEYS }
    val sendJobs = manager.getJobSpecs(candidates.map { it.id }).filter { RateLimitUtil.getSendJobMessageId(it) == id }
    val outcome = SignalDatabase.runInTransaction {
      val current = SignalDatabase.messages.getMessageRecordOrNull(id) ?: return@runInTransaction Outcome.CHANGED
      if (current.threadId != selected.threadId || current.dateSent != selected.dateSent || current.isRemoteDelete) {
        return@runInTransaction Outcome.CHANGED
      }
      val extras = current.messageExtras ?: return@runInTransaction Outcome.CHANGED
      val state = extras.collieSendState and STOPPED.inv()
      if (state == ACCEPTED) return@runInTransaction Outcome.RECEIVED
      if (!eligible(current)) return@runInTransaction Outcome.CHANGED

      if (state == QUEUED && !current.hasDeliveryReceipt()) {
        if (!removeUnsent(current, copies)) return@runInTransaction Outcome.CHANGED
        // The view and its asynchronous draft saver can both disappear before this transaction commits.
        if (!current.isEditMessage && replacement != null) SignalDatabase.drafts.replaceDrafts(current.threadId, replacement)
        Outcome.CANCELED
      } else {
        writeState(id, extras, state or STOPPED)
        SignalDatabase.messages.markAsSentFailed(id)
        if (state == PARTIAL) Outcome.SOME_RECIPIENTS else Outcome.UNCERTAIN
      }
    }

    if (outcome != Outcome.CHANGED && outcome != Outcome.RECEIVED) {
      // Retire only the send. Failing a job also fails other messages ordered behind it.
      sendJobs.forEach { manager.completeIfPending(it.id) }
      if (outcome == Outcome.CANCELED) SignalDatabase.threads.refreshAfterSendCancellation(selected.threadId)
      return confirmation(id) ?: outcome
    }
    return outcome
  }

  // Chat and story broadcasts commit separately. Reserve shared sources until both have inserted copy jobs.
  private val broadcasting = mutableMapOf<AttachmentId, Int>()

  internal fun withBroadcastSources(sources: Set<AttachmentId>, enqueue: () -> Unit) {
    if (!CollieFlags.cancelSending || sources.isEmpty()) return enqueue()
    synchronized(broadcasting) {
      sources.forEach { broadcasting[it] = (broadcasting[it] ?: 0) + 1 }
    }
    try {
      enqueue()
    } finally {
      synchronized(broadcasting) {
        sources.forEach {
          val remaining = broadcasting.getValue(it) - 1
          if (remaining == 0) broadcasting.remove(it) else broadcasting[it] = remaining
        }
      }
    }
  }

  internal fun copySources(): Set<AttachmentId> {
    if (!CollieFlags.cancelSending) return emptySet()
    // Snapshot first. A reservation that has already ended handed off to the durable queue.
    val reserved = synchronized(broadcasting) { broadcasting.keys.toSet() }
    val manager = AppDependencies.jobManager
    val jobs = manager.findMinimalJobs { it.factoryKey == AttachmentCopyJob.KEY }
    return reserved + manager.getJobSpecs(jobs.map { it.id }).map { AttachmentCopyJob.sourceId(it.serializedData) }
  }

  private fun removeUnsent(record: MessageRecord, copies: Set<AttachmentId>): Boolean {
    val messages = SignalDatabase.messages
    val db = messages.writableDatabase
    val id = record.id
    val original = record.originalMessageId?.id
    if (messages.getLatestRevisionIdForChain(original ?: id) != id) return false
    if (original != null) {
      val previousId = messages.getPreviousRevisionId(id, original)
      val previous = messages.getMessageRecordOrNull(previousId) as? MmsMessageRecord ?: return false
      if (previous.threadId != record.threadId || previous.latestRevisionId?.id != id) return false

      // latest_revision_id cascades on delete. Detach the entire chain before deleting the pending tip.
      db.execSQL("UPDATE $TABLE_NAME SET $LATEST_REVISION_ID = ? WHERE $LATEST_REVISION_ID = ?", arrayOf(previousId, id))
      db.execSQL("UPDATE $TABLE_NAME SET $LATEST_REVISION_ID = NULL, $STARRED = ? WHERE $ID = ?", arrayOf(if (record.isStarred) 1 else 0, previousId))
      db.execSQL(
        "UPDATE $TABLE_NAME SET $QUOTE_ID = ? WHERE $THREAD_ID = ? AND $QUOTE_AUTHOR = ? AND $QUOTE_ID = ?",
        arrayOf(previous.dateSent, record.threadId, record.fromRecipient.id.serialize(), record.dateSent)
      )
      SignalDatabase.reactions.moveReactionsToNewMessage(previousId, id)
      messages.movePinnedDetailsToNewMessage(previousId, id)
    }
    if (original == null) {
      // Detach only a draft editing this unsent original. Its text, mentions and styles remain local.
      db.execSQL(
        "DELETE FROM ${DraftTable.TABLE_NAME} WHERE ${DraftTable.THREAD_ID} = ? AND ${DraftTable.DRAFT_TYPE} = ? AND ${DraftTable.DRAFT_VALUE} = ?",
        arrayOf(record.threadId, DraftTable.Draft.MESSAGE_EDIT, MessageId(id).serialize())
      )
    }
    val shared = if (copies.isEmpty()) emptyList() else SignalDatabase.attachments.getAttachmentsForMessage(id).map { it.attachmentId }.filter { it in copies }
    if (shared.isNotEmpty()) SignalDatabase.attachments.updateMessageId(shared, AttachmentTable.PREUPLOAD_MESSAGE_ID, false)
    messages.deleteMessage(id, record.threadId, updateThread = false)
    return true
  }
}
