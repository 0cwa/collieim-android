/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messages

import android.app.Application
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.database.GroupReceiptTable
import org.thoughtcrime.securesms.database.MessageTable.SyncMessageId
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.MessageId
import org.thoughtcrime.securesms.database.model.MessageSourceKind
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.database.model.databaseprotos.MessageExtras
import org.thoughtcrime.securesms.database.model.databaseprotos.ProfileChangeDetails
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.GroupTestingUtils.TestGroupInfo
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import org.thoughtcrime.securesms.util.MediaUtil
import org.whispersystems.signalservice.api.crypto.EnvelopeMetadata
import org.whispersystems.signalservice.internal.push.AttachmentPointer
import org.whispersystems.signalservice.internal.push.Content
import org.whispersystems.signalservice.internal.push.DataMessage
import org.whispersystems.signalservice.internal.push.EditMessage
import org.whispersystems.signalservice.internal.push.Envelope
import org.whispersystems.signalservice.internal.push.SyncMessage
import org.whispersystems.signalservice.internal.push.SyncMessage.Sent

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class GroupTranscriptReceiptsTest {
  @get:Rule val recipients = RecipientTestRule(mockSignalStoreCompanion = true)

  private lateinit var first: RecipientId
  private lateinit var second: RecipientId
  private lateinit var third: RecipientId
  private lateinit var group: TestGroupInfo
  private val receipts get() = SignalDatabase.groupReceipts

  @Before
  fun setUp() {
    mockkObject(CollieFlags, MessageContentProcessor.Companion)
    every { CollieFlags.cancelSending } returns true
    every { MessageContentProcessor.handleGv2PreProcessing(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns MessageContentProcessor.Gv2PreProcessResult.GROUP_UP_TO_DATE
    every { SignalStore.rateLimit } returns mockk(relaxed = true)
    every { RemoteConfig.regularDeleteThreshold } returns 86_400L
    every { RemoteConfig.adminDeleteThreshold } returns 86_400L
    first = recipients.createRecipient("Casey")
    second = recipients.createRecipient("Taylor")
    third = recipients.createRecipient("Jordan")
    group = recipients.createGroup(first, second, third)
  }

  @After
  fun tearDown() {
    unmockkObject(CollieFlags, MessageContentProcessor.Companion)
  }

  private fun status(id: RecipientId, unidentified: Boolean = false) =
    Sent.UnidentifiedDeliveryStatus(destinationServiceIdBinary = Recipient.resolved(id).requireServiceId().toByteString(), unidentified = unidentified)

  private fun transcript(time: Long, target: Long? = null, destination: TestGroupInfo = group, attachments: List<AttachmentPointer> = emptyList()): Sent {
    val data = DataMessage(timestamp = time, body = "Revision $time", groupV2 = destination.groupV2Context, attachments = attachments)
    return Sent(
      timestamp = time,
      message = if (target == null) data else null,
      editMessage = target?.let { EditMessage(targetSentTimestamp = it, dataMessage = data) },
      unidentifiedStatus = listOf(status(first, true))
    )
  }

  private fun receive(sent: Sent, device: Int = 2, source: RecipientId = recipients.self) {
    SyncMessageProcessor.process(
      AppDependencies.application, Recipient.self(), Recipient.self(),
      Envelope(clientTimestamp = 500, serverTimestamp = 501), Content(syncMessage = SyncMessage(sent = sent)),
      EnvelopeMetadata(Recipient.resolved(source).requireServiceId(), null, device, false, null, recipients.selfAci, 0), null, OneTimeBatchCache()
    )
  }

  private fun find(time: Long, destination: TestGroupInfo = group) =
    SignalDatabase.messages.getMessageIdOrNull(SyncMessageId(recipients.self, time), recipients.threadFor(destination.recipientId))

  private fun row(id: Long) = SignalDatabase.messages.getMessageRecord(id) as MmsMessageRecord
  private fun statuses(id: Long) = receipts.getGroupReceiptInfo(id).associateBy { it.recipientId }

  @Test
  fun fullRetryMergesOnlyItsGroupAndKeepsStrongerAndUnidentifiedEvidence() {
    val other = recipients.createGroup(first, second)
    receive(transcript(100, destination = other))
    val otherId = checkNotNull(find(100, other))
    val untouched = statuses(otherId)
    val initial = transcript(100)
    receive(initial)
    val id = checkNotNull(find(100))
    assertEquals(GroupReceiptTable.STATUS_UNKNOWN, statuses(id).getValue(second).status)
    receipts.update(first, id, GroupReceiptTable.STATUS_READ, 120)
    val read = statuses(id).getValue(first)
    assertTrue(read.isUnidentified)

    // One previously unknown recipient and one with no row. A replay must not insert twice.
    SignalDatabase.writableDatabase.execSQL("DELETE FROM group_receipts WHERE mms_id = ? AND address = ?", arrayOf(id, third.serialize()))
    val outsider = recipients.createRecipient("Morgan")
    val retry = initial.copy(unidentifiedStatus = listOf(status(first), status(second, true), status(third), status(outsider)))
    receive(retry)
    receive(retry)
    val merged = statuses(id)
    assertEquals(3, receipts.getGroupReceiptInfo(id).size)
    assertEquals(read, merged[first])
    assertEquals(GroupReceiptTable.STATUS_UNDELIVERED, merged.getValue(second).status)
    assertTrue(merged.getValue(second).isUnidentified)
    assertEquals(GroupReceiptTable.STATUS_UNDELIVERED, merged.getValue(third).status)
    assertEquals(untouched, statuses(otherId))
    assertEquals(id, find(100))
    assertNull(row(id).latestRevisionId)
  }

  @Test
  fun retryOfEarlierEditUpdatesOnlyThatRevisionEvenWhenANewerEditExists() {
    receive(transcript(100))
    val edit = transcript(101, target = 100)
    receive(edit)
    receive(transcript(102, target = 101))
    val original = checkNotNull(find(100))
    val prior = checkNotNull(find(101))
    val latest = checkNotNull(find(102))
    val before = statuses(latest)
    val originalBefore = statuses(original)
    val firstBefore = statuses(prior).getValue(first)
    receive(edit.copy(unidentifiedStatus = listOf(status(second))))
    assertEquals(GroupReceiptTable.STATUS_UNDELIVERED, statuses(prior).getValue(second).status)
    assertEquals(firstBefore, statuses(prior)[first])
    assertEquals(before, statuses(latest))
    assertEquals(originalBefore, statuses(original))
    assertEquals(MessageId(latest), row(prior).latestRevisionId)
    assertEquals(MessageId(latest), row(original).latestRevisionId)
    assertEquals("Revision 102", row(latest).body)
    assertNull(row(latest).latestRevisionId)
  }

  @Test
  fun concurrentTextEditRetryUsesTheSendersTarget() = concurrentEditRetry(media = false)

  @Test
  fun concurrentMediaEditRetryUsesTheSendersTarget() = concurrentEditRetry(media = true)

  private fun concurrentEditRetry(media: Boolean) {
    val attachments = if (media) {
      // Long text is the attachment type carried by the edit itself.
      listOf(
        AttachmentPointer(
          cdnKey = "test-text", cdnNumber = 3, contentType = MediaUtil.LONG_TEXT,
          key = ByteArray(64).toByteString(), digest = ByteArray(32).toByteString(), size = 100
        )
      )
    } else {
      emptyList()
    }
    fun revision(time: Long, target: Long? = null) = transcript(time, target, attachments = attachments)

    // Devices 2 and 3 independently edit A. The local chain becomes A -> B -> C -> D.
    receive(revision(100))
    receive(revision(101, 100), device = 2)
    val c = revision(102, 100)
    receive(c, device = 3)
    receive(revision(103, 102), device = 2)
    val aId = checkNotNull(find(100))
    val bId = checkNotNull(find(101))
    val cId = checkNotNull(find(102))
    val dId = checkNotNull(find(103))
    assertEquals(bId, SignalDatabase.messages.getPreviousRevisionId(cId, aId))
    assertEquals(100L, row(cId).messageExtras?.collieSyncedEditTargetTimestamp)
    assertEquals(3, row(cId).verifiedSourceDeviceId)
    if (media) assertEquals(MediaUtil.LONG_TEXT, SignalDatabase.attachments.getAttachmentsForMessage(cId).single().contentType)
    val untouched = listOf(aId, bId, dId).associateWith(::statuses)
    val more = listOf(status(second))
    receive(revision(102, 101).copy(unidentifiedStatus = more), device = 3)
    receive(c.copy(unidentifiedStatus = more), device = 2)
    assertEquals(GroupReceiptTable.STATUS_UNKNOWN, statuses(cId).getValue(second).status)
    receive(c.copy(unidentifiedStatus = more), device = 3)
    assertEquals(GroupReceiptTable.STATUS_UNDELIVERED, statuses(cId).getValue(second).status)
    assertEquals(untouched, untouched.keys.associateWith(::statuses))
    assertEquals(MessageId(dId), row(cId).latestRevisionId)
    assertEquals(MessageId(dId), row(bId).latestRevisionId)
    assertNull(row(dId).latestRevisionId)
    assertEquals("Revision 103", row(dId).body)
  }

  @Test
  fun syncedEditMetadataPreservesOtherExtrasAndRespectsBetaAndGroupScope() {
    val extras = MessageExtras(profileChangeDetails = ProfileChangeDetails())
    val outgoing = OutgoingMessage(
      threadRecipient = Recipient.resolved(group.recipientId), sentTimeMillis = 101, messageToEdit = 1,
      sourceKind = MessageSourceKind.SYNCED_SENT_TRANSCRIPT, sourceDeviceId = 2, messageExtras = extras
    )
    val sent = transcript(101, target = 100)
    assertEquals(extras.copy(collieSyncedEditTargetTimestamp = 100), outgoing.withSyncedGroupEditTarget(sent).messageExtras)
    assertEquals(extras, outgoing.copy(threadRecipient = Recipient.resolved(second)).withSyncedGroupEditTarget(sent).messageExtras)
    assertEquals(extras, outgoing.copy(sourceKind = MessageSourceKind.UNKNOWN).withSyncedGroupEditTarget(sent).messageExtras)
    every { CollieFlags.cancelSending } returns false
    assertEquals(outgoing, outgoing.withSyncedGroupEditTarget(sent))
  }

  @Test
  fun oldRowsAcceptOnlyExactReceiptUpdatesWithoutAttributingADevice() {
    val other = recipients.createGroup(first, second)
    receive(transcript(100, destination = other))
    val otherId = checkNotNull(find(100, other))
    val initial = transcript(100)
    receive(initial)
    val id = checkNotNull(find(100))
    val db = SignalDatabase.writableDatabase
    db.execSQL("UPDATE message SET source_kind = 0, source_device_id = NULL WHERE _id IN (?, ?)", arrayOf(id, otherId))
    val otherBefore = statuses(otherId)
    val before = statuses(id)
    val full = initial.copy(unidentifiedStatus = listOf(status(second)))
    val update = full.copy(isRecipientUpdate = true)
    receive(full)
    receive(update, source = second)
    receive(update, device = 0)
    receive(update.copy(message = update.message!!.copy(timestamp = 101)))
    db.execSQL("UPDATE message SET source_device_id = 3 WHERE _id = ?", arrayOf(id))
    receive(update)
    db.execSQL("UPDATE message SET source_device_id = NULL WHERE _id = ?", arrayOf(id))
    assertEquals(before, statuses(id))
    receive(update)
    assertEquals(GroupReceiptTable.STATUS_UNDELIVERED, statuses(id).getValue(second).status)
    assertEquals(before[first], statuses(id)[first])
    assertEquals(otherBefore, statuses(otherId))
    assertEquals(MessageSourceKind.UNKNOWN, row(id).sourceKind)
    assertNull(row(id).sourceDeviceId)
    assertNull(row(id).verifiedSourceDeviceId)
    assertNull(row(id).messageExtras)
  }

  @Test
  fun receiptUpdatesRequireMatchingGroupDeviceAuthorAndRevision() {
    val initial = transcript(100)
    receive(initial)
    val id = checkNotNull(find(100))
    val before = statuses(id)
    val update = initial.copy(isRecipientUpdate = true, unidentifiedStatus = listOf(status(second)))
    receive(update, device = 3)
    receive(update, source = second)
    receive(update.copy(message = update.message!!.copy(timestamp = 101)))
    val other = recipients.createGroup(first, second)
    receive(update.copy(message = update.message!!.copy(groupV2 = other.groupV2Context)))
    assertNull(find(100, other))
    assertEquals(before, statuses(id))

    val local = recipients.insertOutgoingMessage(group.recipientId, sentTimeMillis = 103)
    SignalDatabase.messages.markAsSent(local)
    assertTrue(checkNotNull(row(local).messageExtras).collieSendState != 0)
    receipts.deleteRowsForMessage(local)
    receipts.insert(listOf(second), local, GroupReceiptTable.STATUS_UNKNOWN, 103)
    receive(transcript(103).copy(isRecipientUpdate = true, unidentifiedStatus = listOf(status(second))))
    assertEquals(GroupReceiptTable.STATUS_UNKNOWN, statuses(local).getValue(second).status)

    receive(update)
    assertEquals(GroupReceiptTable.STATUS_UNDELIVERED, statuses(id).getValue(second).status)
    assertEquals(before[first], statuses(id)[first])
  }

  @Test
  fun mismatchedFullEditTargetCannotAlterHistoryOrReceipts() {
    receive(transcript(100))
    receive(transcript(101, target = 100))
    val edit = checkNotNull(find(101))
    val before = statuses(edit)
    receive(transcript(101, target = 99).copy(unidentifiedStatus = listOf(status(second))))
    receive(transcript(101).copy(unidentifiedStatus = listOf(status(second))))
    assertEquals(before, statuses(edit))
    assertEquals(MessageId(edit), row(checkNotNull(find(100))).latestRevisionId)
    assertNull(row(edit).latestRevisionId)
  }
}
