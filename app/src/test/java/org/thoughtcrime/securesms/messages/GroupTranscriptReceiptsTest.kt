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
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.GroupTestingUtils.TestGroupInfo
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import org.whispersystems.signalservice.api.crypto.EnvelopeMetadata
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

  private fun transcript(time: Long, target: Long? = null, destination: TestGroupInfo = group): Sent {
    val data = DataMessage(timestamp = time, body = "Revision $time", groupV2 = destination.groupV2Context)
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
