/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import android.app.Application
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.database.select
import org.signal.core.util.readToSingleObject
import org.signal.core.util.requireInt
import org.signal.core.util.requireIntOrNull
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.database.model.InMemoryMessageRecord
import org.thoughtcrime.securesms.database.model.MessageSourceKind
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.payments.Payment
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import io.mockk.mockk

@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class MessageTableTest_sourceProvenance {

  @get:Rule val recipients = RecipientTestRule()

  private lateinit var senderId: RecipientId
  private var threadId: Long = 0

  @Before
  fun setUp() {
    senderId = recipients.createRecipient("Sender Name")
    threadId = SignalDatabase.threads.getOrCreateThreadIdFor(senderId, false, ThreadTable.DistributionTypes.DEFAULT)
  }

  @Test
  fun incomingCipherSourceIsStoredSeparatelyFromLegacyFromDeviceId() {
    val id = SignalDatabase.messages.insertMessageInbox(
      IncomingMessage(
        type = MessageType.NORMAL,
        from = senderId,
        sentTimeMillis = 100,
        serverTimeMillis = 100,
        receivedTimeMillis = 101,
        body = "received",
        sourceKind = MessageSourceKind.INCOMING_CIPHER,
        sourceDeviceId = 7
      ),
      threadId
    ).get().messageId

    assertSource(id, MessageSourceKind.INCOMING_CIPHER.databaseValue, 7)

    val record = SignalDatabase.messages.getMessageRecord(id)
    assertThat(record.sourceKind).isEqualTo(MessageSourceKind.INCOMING_CIPHER)
    assertThat(record.sourceDeviceId).isEqualTo(7)
    assertThat(record.verifiedSourceDeviceId).isEqualTo(7)

    val withAttachments = MessageTable.withAttachmentData(record)
    assertThat(withAttachments.sourceKind).isEqualTo(MessageSourceKind.INCOMING_CIPHER)
    assertThat(withAttachments.sourceDeviceId).isEqualTo(7)
    assertThat(withAttachments.verifiedSourceDeviceId).isEqualTo(7)
  }

  @Test
  fun ordinarySyntheticIncomingRowsRemainUnknown() {
    val id = SignalDatabase.messages.insertMessageInbox(
      IncomingMessage(
        type = MessageType.NORMAL,
        from = senderId,
        sentTimeMillis = 200,
        serverTimeMillis = 200,
        receivedTimeMillis = 201,
        body = "synthetic or imported"
      ),
      threadId
    ).get().messageId

    assertSource(id, MessageSourceKind.UNKNOWN.databaseValue, null)

    val record = MessageTable.withAttachmentData(SignalDatabase.messages.getMessageRecord(id))
    assertThat(record.sourceKind).isEqualTo(MessageSourceKind.UNKNOWN)
    assertThat(record.sourceDeviceId).isNull()
    assertThat(record.verifiedSourceDeviceId).isNull()
  }

  @Test
  fun syncedSentSourceCanBeStoredOnTranscriptRows() {
    val recipient = Recipient.resolved(senderId)
    val id = SignalDatabase.messages.insertMessageOutbox(
      OutgoingMessage.text(recipient, "sent", 0, 300).copy(
        sourceKind = MessageSourceKind.SYNCED_SENT_TRANSCRIPT,
        sourceDeviceId = 9
      ),
      threadId
    ).messageId

    assertSource(id, MessageSourceKind.SYNCED_SENT_TRANSCRIPT.databaseValue, 9)

    val record = SignalDatabase.messages.getMessageRecord(id)
    assertThat(record.sourceKind).isEqualTo(MessageSourceKind.SYNCED_SENT_TRANSCRIPT)
    assertThat(record.sourceDeviceId).isEqualTo(9)
    assertThat(record.verifiedSourceDeviceId).isEqualTo(9)

    val withAttachments = MessageTable.withAttachmentData(record)
    assertThat(withAttachments.sourceKind).isEqualTo(MessageSourceKind.SYNCED_SENT_TRANSCRIPT)
    assertThat(withAttachments.sourceDeviceId).isEqualTo(9)
    assertThat(withAttachments.verifiedSourceDeviceId).isEqualTo(9)
  }

  @Test
  fun ordinaryOutgoingRowsDoNotInferSourceFromDirectionOrFromDeviceId() {
    val id = SignalDatabase.messages.insertMessageOutbox(
      OutgoingMessage.text(threadRecipient = Recipient.resolved(senderId), body = "local", expiresIn = 0, sentTimeMillis = 400),
      threadId
    ).messageId

    assertSource(id, MessageSourceKind.UNKNOWN.databaseValue, null)
    val legacyFromDeviceId = SignalDatabase.readableDatabase
      .select(MessageTable.FROM_DEVICE_ID)
      .from(MessageTable.TABLE_NAME)
      .where("${MessageTable.ID} = ?", id)
      .run()
      .readToSingleObject { it.requireIntOrNull(MessageTable.FROM_DEVICE_ID) }
    assertThat(legacyFromDeviceId).isNotNull()

    val record = MessageTable.withAttachmentData(SignalDatabase.messages.getMessageRecord(id))
    assertThat(record.fromDeviceId).isEqualTo(legacyFromDeviceId)
    assertThat(record.sourceKind).isEqualTo(MessageSourceKind.UNKNOWN)
    assertThat(record.sourceDeviceId).isNull()
    assertThat(record.verifiedSourceDeviceId).isNull()
  }

  @Test
  fun mmsMessageRecordCopyMethodsPreserveSourceProvenance() {
    val original = FakeMessageRecords.buildMediaMmsMessageRecord(
      recipientDeviceId = 1,
      sourceKind = MessageSourceKind.INCOMING_CIPHER,
      sourceDeviceId = 5
    )

    val copies: List<MmsMessageRecord> = listOf(
      original.withIncomingType(),
      original.withReactions(emptyList()),
      original.withoutQuote(),
      original.withAttachments(emptyList()),
      original.withPayment(mockk<Payment>()),
      original.withCall(null),
      original.withPoll(null)
    )

    copies.forEach { copy ->
      assertThat(copy.sourceKind).isEqualTo(MessageSourceKind.INCOMING_CIPHER)
      assertThat(copy.sourceDeviceId).isEqualTo(5)
      assertThat(copy.verifiedSourceDeviceId).isEqualTo(5)
    }
  }

  @Test
  fun verifiedSourceDeviceIdRejectsUnknownNullZeroAndNegative() {
    val unknownWithId = FakeMessageRecords.buildMediaMmsMessageRecord(
      recipientDeviceId = 3,
      sourceKind = MessageSourceKind.UNKNOWN,
      sourceDeviceId = 3
    )
    assertThat(unknownWithId.verifiedSourceDeviceId).isNull()

    val zeroDeviceId = FakeMessageRecords.buildMediaMmsMessageRecord(
      recipientDeviceId = 3,
      sourceKind = MessageSourceKind.INCOMING_CIPHER,
      sourceDeviceId = 0
    )
    assertThat(zeroDeviceId.verifiedSourceDeviceId).isNull()

    val negativeDeviceId = FakeMessageRecords.buildMediaMmsMessageRecord(
      recipientDeviceId = 3,
      sourceKind = MessageSourceKind.SYNCED_SENT_TRANSCRIPT,
      sourceDeviceId = -1
    )
    assertThat(negativeDeviceId.verifiedSourceDeviceId).isNull()

    val nullDeviceId = FakeMessageRecords.buildMediaMmsMessageRecord(
      recipientDeviceId = 3,
      sourceKind = MessageSourceKind.INCOMING_CIPHER,
      sourceDeviceId = null
    )
    assertThat(nullDeviceId.verifiedSourceDeviceId).isNull()

    val inMemory = InMemoryMessageRecord.RemovedContactHidden(threadId)
    assertThat(inMemory.sourceKind).isEqualTo(MessageSourceKind.UNKNOWN)
    assertThat(inMemory.sourceDeviceId).isNull()
    assertThat(inMemory.verifiedSourceDeviceId).isNull()
  }

  private fun assertSource(messageId: Long, expectedKind: Int, expectedDeviceId: Int?) {
    val values = checkNotNull(
      SignalDatabase.readableDatabase
        .select(MessageTable.SOURCE_KIND, MessageTable.SOURCE_DEVICE_ID)
        .from(MessageTable.TABLE_NAME)
        .where("${MessageTable.ID} = ?", messageId)
        .run()
        .readToSingleObject { it.requireInt(MessageTable.SOURCE_KIND) to it.requireIntOrNull(MessageTable.SOURCE_DEVICE_ID) }
    )

    assertThat(values.first).isEqualTo(expectedKind)
    if (expectedDeviceId == null) {
      assertThat(values.second).isNull()
    } else {
      assertThat(values.second).isEqualTo(expectedDeviceId)
    }
  }
}
