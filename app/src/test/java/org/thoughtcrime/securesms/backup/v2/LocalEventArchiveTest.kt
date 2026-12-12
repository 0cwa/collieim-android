/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.backup.v2

import android.app.Application
import android.database.MatrixCursor
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.archive.proto.ChatItem
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.backup.v2.exporters.BackupMessageRecord
import org.thoughtcrime.securesms.backup.v2.exporters.ChatItemArchiveExporter
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.MessageTypes
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.testutil.SystemOutLogger

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class LocalEventArchiveTest {

  @Before
  fun setUp() {
    Log.initialize(SystemOutLogger())
    mockkObject(CollieFlags)
    every { CollieFlags.eventRetention } returns true
  }

  @After
  fun tearDown() {
    unmockkObject(CollieFlags)
  }

  @Test
  fun `timer off retains zero in the notice and keeps its separate expiry`() {
    val item = requireNotNull(exportNotice(deadline = 172_801_001L))

    assertThat(item.updateMessage?.expirationTimerChange?.expiresInMs).isEqualTo(0L)
    assertThat(item.expireStartDate).isEqualTo(1_001L)
    assertThat(item.expiresInMs).isEqualTo(172_800_000L)
  }

  @Test
  fun `short lived notices follow the existing backup cutoff`() {
    assertThat(exportNotice(deadline = 10_000L)).isNull()
  }

  @Test
  fun `linked transfer preserves deadline when received timestamp is after expiry`() {
    val deadline = 172_801_001L
    val item = requireNotNull(exportNotice(deadline, dateReceived = deadline + 60_000L, mode = BackupMode.LINK_SYNC))

    assertThat(item.updateMessage?.expirationTimerChange?.expiresInMs).isEqualTo(0L)
    assertThat(item.expireStartDate).isEqualTo(2_000L)
    assertThat(item.expiresInMs).isEqualTo(deadline - 2_000L)
  }

  @Test
  fun `remote backup keeps a skewed notice with more than a day remaining`() {
    val deadline = 172_801_001L
    val item = requireNotNull(exportNotice(deadline, dateReceived = deadline + 60_000L, mode = BackupMode.REMOTE))

    assertThat(item.updateMessage?.expirationTimerChange?.expiresInMs).isEqualTo(0L)
    assertThat(item.expireStartDate).isEqualTo(2_000L)
    assertThat(item.expiresInMs).isEqualTo(deadline - 2_000L)
  }

  @Test
  fun `when eventRetention is false, local event expiry is omitted from exported timer notice`() {
    every { CollieFlags.eventRetention } returns false
    val item = requireNotNull(exportNotice(deadline = 172_801_001L))

    assertThat(item.updateMessage?.expirationTimerChange?.expiresInMs).isEqualTo(0L)
    assertThat(item.expireStartDate).isNull()
    assertThat(item.expiresInMs).isNull()
  }

  private fun exportNotice(deadline: Long, dateReceived: Long = 1_001L, mode: BackupMode = BackupMode.LOCAL): ChatItem? {
    val db = mockk<SignalDatabase>(relaxed = true)
    every { db.mentionTable.getMentionsForMessages(any()) } returns emptyMap()
    every { db.reactionTable.getReactionsForMessages(any()) } returns emptyMap()
    every { db.attachmentTable.getAttachmentsForMessagesArchive(any()) } returns emptyMap()
    every { db.groupReceiptTable.getGroupReceiptInfoForMessages(any()) } returns emptyMap()
    every { db.pollTable.getPollsForMessages(any(), any()) } returns emptyMap()

    val exportState = ExportState(backupTime = 2_000, backupMode = mode, selfRecipientId = RecipientId.from(1)).apply {
      recipientIds += setOf(1L, 2L)
      contactRecipientIds += setOf(1L, 2L)
      threadIds += 10L
      threadIdToRecipientId[10L] = 2L
      recipientIdToE164[2L] = 1_555_000_0002L
    }

    return ChatItemArchiveExporter(
      db = db,
      selfRecipientId = RecipientId.from(1),
      noteToSelfThreadId = 99L,
      backupStartTime = 2_000,
      batchSize = 100,
      exportState = exportState,
      cursorGenerator = { _, _ -> MatrixCursor(arrayOf(MessageTable.ID)) }
    ).use { exporter ->
      exporter.records = linkedMapOf(1L to notice(deadline, dateReceived))
      exporter.next()
    }
  }

  private fun notice(deadline: Long, dateReceived: Long) = BackupMessageRecord(
    id = 1L,
    dateSent = 1_000,
    dateReceived = dateReceived,
    dateServer = 1_000,
    type = MessageTypes.BASE_INBOX_TYPE or MessageTypes.SECURE_MESSAGE_BIT or MessageTypes.PUSH_MESSAGE_BIT or MessageTypes.EXPIRATION_TIMER_UPDATE_BIT,
    threadId = 10L,
    body = null,
    bodyRanges = null,
    fromRecipientId = 2L,
    toRecipientId = 1L,
    expiresIn = 0,
    expireStarted = 0,
    localEventExpiresAt = deadline,
    sealedSender = false,
    linkPreview = null,
    sharedContacts = null,
    quoteTargetSentTimestamp = 0,
    quoteAuthor = 0,
    quoteBody = null,
    quoteMissingState = org.thoughtcrime.securesms.mms.QuoteMissingState.None,
    quoteGroupRecipientId = null,
    quoteBodyRanges = null,
    quoteType = 0,
    originalMessageId = null,
    parentStoryId = 0,
    latestRevisionId = null,
    hasDeliveryReceipt = false,
    hasReadReceipt = false,
    viewed = false,
    receiptTimestamp = 0,
    read = true,
    networkFailureRecipientIds = emptySet(),
    identityMismatchRecipientIds = emptySet(),
    baseType = MessageTypes.BASE_INBOX_TYPE,
    messageExtras = null,
    viewOnce = false,
    pinnedAt = 0,
    pinnedUntil = 0,
    deletedBy = null,
    messageExtrasSize = 0
  )
}
