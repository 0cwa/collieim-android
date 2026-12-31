/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.jobs

import android.app.Application
import androidx.core.content.contentValuesOf
import arrow.core.left
import arrow.core.right
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.database.AttachmentId
import org.signal.core.models.recipients.RecipientId
import org.signal.network.service.MessageService
import org.signal.network.service.SendRequest
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.conversation.ConversationArgs
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.conversation.ConversationMessage
import org.thoughtcrime.securesms.conversation.drafts.DraftRepository
import org.thoughtcrime.securesms.conversation.drafts.replacementDraft
import org.thoughtcrime.securesms.conversation.mutiselect.MultiselectPart
import org.thoughtcrime.securesms.conversation.v2.cancelSendingTarget
import org.thoughtcrime.securesms.crypto.SealedSenderAccessUtil
import org.thoughtcrime.securesms.database.AttachmentTable
import org.thoughtcrime.securesms.database.DraftTable
import org.thoughtcrime.securesms.database.GroupTable
import org.thoughtcrime.securesms.database.MessageTestHelper
import org.thoughtcrime.securesms.database.SendCancellation
import org.thoughtcrime.securesms.database.SendCancellation.Outcome
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.MessageId
import org.thoughtcrime.securesms.database.model.MessageSourceKind
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.database.model.ReactionRecord
import org.thoughtcrime.securesms.database.model.RecipientRecord
import org.thoughtcrime.securesms.database.model.StoryType
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.groups.v2.admission.GroupAdmission
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobmanager.JobManager
import org.thoughtcrime.securesms.jobmanager.JsonJobData
import org.thoughtcrime.securesms.jobmanager.persistence.JobSpec
import org.thoughtcrime.securesms.messages.GroupSendUtil
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.serviceIdsToUnidentifiedStatus
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.mms.QuoteId
import org.thoughtcrime.securesms.mms.QuoteMissingState
import org.thoughtcrime.securesms.mms.QuoteModel
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.recipients.RecipientUtil
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import org.thoughtcrime.securesms.util.toDataMessage
import org.whispersystems.signalservice.api.SignalServiceMessageSender
import org.whispersystems.signalservice.api.crypto.ContentHint
import org.whispersystems.signalservice.api.crypto.EnvelopeContent
import org.whispersystems.signalservice.api.messages.SendMessageResult
import org.whispersystems.signalservice.api.messages.SignalServiceDataMessage
import org.whispersystems.signalservice.api.push.SignalServiceAddress
import org.whispersystems.signalservice.internal.push.Content
import org.whispersystems.signalservice.internal.push.DataMessage
import org.whispersystems.signalservice.internal.push.EditMessage
import org.whispersystems.signalservice.internal.push.http.PartialSendCompleteListener
import java.io.IOException
import java.util.Optional
import java.util.function.Predicate

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class SendCancellationTest {
  @get:Rule val recipients = RecipientTestRule()

  private lateinit var contact: RecipientId
  private var thread = 0L
  private val db get() = SignalDatabase.writableDatabase
  private val manager = mockk<JobManager>(relaxed = true)
  private val jobs = mutableListOf<JobSpec>()

  @Before
  fun setUp() {
    mockkObject(CollieFlags)
    every { CollieFlags.cancelSending } returns true
    every { RemoteConfig.regularDeleteThreshold } returns 86_400L
    every { RemoteConfig.adminDeleteThreshold } returns 86_400L
    every { AppDependencies.jobManager } returns manager
    every { manager.findMinimalJobs(any()) } answers {
      val filter = firstArg<Predicate<MinimalJobSpec>>()
      jobs.map { spec ->
        mockk<MinimalJobSpec> {
          every { id } returns spec.id
          every { factoryKey } returns spec.factoryKey
        }
      }.filter { filter.test(it) }
    }
    every { manager.getJobSpecs(any()) } answers { jobs.filter { it.id in firstArg<Collection<String>>() } }
    contact = recipients.createRecipient("Casey")
    thread = recipients.threadFor(contact)
  }

  @After
  fun tearDown() {
    unmockkObject(CollieFlags)
  }

  private fun insert(time: Long, edit: Long = 0): Long {
    val message = OutgoingMessage(recipient = Recipient.resolved(contact), body = "Revision $time", timestamp = time, isSecure = true, messageToEdit = edit)
    return recipients.insertOutgoingMessage(message, thread)
  }

  private fun record(id: Long) = SignalDatabase.messages.getMessageRecord(id) as MmsMessageRecord

  private fun queue(key: String, data: ByteArray?, name: String) {
    jobs += mockk<JobSpec> {
      every { id } returns name
      every { factoryKey } returns key
      every { serializedData } returns data
    }
  }

  private fun job(id: Long) = IndividualSendJobV2(id, Recipient.resolved(contact), hasMedia = false, isScheduledSend = false)

  @Test
  fun selectionOffersCancellationForOnePendingRevisionIncludingAttachmentParts() {
    fun message(id: Long): ConversationMessage {
      val revision = record(id)
      return mockk { every { messageRecord } returns revision }
    }
    val original = insert(100)
    SignalDatabase.messages.markAsSent(original)
    val edit = insert(101, original)
    val selected = message(edit)
    val text = MultiselectPart.Text(selected)
    val attachment = MultiselectPart.Attachments(selected)
    val next = MultiselectPart.Message(message(insert(102)))

    assertEquals(edit, cancelSendingTarget(setOf(text))?.id)
    assertEquals(edit, cancelSendingTarget(setOf(attachment))?.id)
    assertEquals(edit, cancelSendingTarget(setOf(text, attachment))?.id)
    assertEquals(next.getMessageRecord().id, cancelSendingTarget(setOf(next))?.id)
    assertNull(cancelSendingTarget(setOf(attachment, next)))
    assertNull(cancelSendingTarget(setOf(MultiselectPart.Message(message(original)))))
    assertNull(cancelSendingTarget(emptySet()))
    every { CollieFlags.cancelSending } returns false
    assertNull(cancelSendingTarget(setOf(text)))
  }

  @Test
  fun offlineCancelRetiresOnlySelectedJobsAndRehydratedJobCannotSend() {
    val id = insert(100)
    val next = insert(101)
    val saved = job(id)
    queue(saved.factoryKey, saved.serialize(), "selected")
    queue(saved.factoryKey, job(next).serialize(), "other")
    val beforeNetwork = checkNotNull(SendCancellation.beforeSend(id))
    assertEquals(Outcome.CANCELED, SendCancellation.cancel(record(id)))
    assertNull(SignalDatabase.messages.getMessageRecordOrNull(id))
    verify(exactly = 1) { manager.completeIfPending("selected") }
    verify(exactly = 0) { manager.completeIfPending("other") }
    assertThrows(SendCancellation.Stopped::class.java) { beforeNetwork() }
    val restored = IndividualSendJobV2.Factory().create(saved.parameters, saved.serialize())
    assertTrue(restored.run().isSuccess)
    assertTrue(SendCancellation.beginDispatch(next))
    assertTrue(record(next).isPending)
  }

  @Test
  fun lastMessageCancellationKeepsThreadAndDraft() {
    val id = insert(100)
    SignalDatabase.drafts.replaceDrafts(thread, listOf(DraftTable.Draft(DraftTable.Draft.TEXT, "Next thought")))
    assertEquals(Outcome.CANCELED, SendCancellation.cancel(record(id)))
    SignalDatabase.threads.updateAfterInsert(thread, true)
    assertEquals("Next thought", SignalDatabase.drafts.getDrafts(thread).single().value)
    assertEquals(thread, recipients.threadFor(contact))
  }

  @Test
  fun cancelingOriginalDetachesOnlyItsEditDraftAndLateSaveReopensAsUnsentText() {
    val original = insert(100)
    val draft = listOf(
      DraftTable.Draft(DraftTable.Draft.TEXT, "Meet at the main entrance."),
      DraftTable.Draft(DraftTable.Draft.MESSAGE_EDIT, MessageId(original).serialize())
    )
    SignalDatabase.drafts.replaceDrafts(thread, draft)
    assertEquals(Outcome.CANCELED, SendCancellation.cancel(record(original)))
    assertEquals(draft.first().value, SignalDatabase.drafts.getDrafts(thread).single().value)
    assertNull(SignalDatabase.messages.getMessageRecordOrNull(original))

    // A queued save from before cancellation can land after the row is gone.
    SignalDatabase.drafts.replaceDrafts(thread, draft)
    val restored = restoreDraft()
    assertEquals(DraftRepository.ShareOrDraftData.SetText(draft.first().value), restored.first)
    assertEquals(draft.first().value, restored.second!!.single().value)
    assertNull(SignalDatabase.messages.getMessageRecordOrNull(original))
  }

  private fun restoreDraft(): Pair<DraftRepository.ShareOrDraftData?, DraftTable.Drafts?> {
    every { recipients.signalStore.misc.lastProcessedShareDataTimestamp } returns 0L
    val args = ConversationArgs(
      recipientId = contact, threadId = thread, draftText = null, draftMedia = null, draftContentType = null,
      media = null, stickerLocator = null, isBorderless = false, distributionType = 0, startingPosition = -1,
      isFirstTimeInSelfCreatedGroup = false, isWithSearchOpen = false, giftBadge = null, shareDataTimestamp = -1,
      conversationScreenType = ConversationIntents.ConversationScreenType.NORMAL
    )
    return checkNotNull(DraftRepository(conversationArguments = args).getShareOrDraftData().blockingGet())
  }

  @Test
  fun cancellationCommitsReplacementEvenIfComposerIsDisposedAndAnOlderSaveRunsLast() {
    val quoted = insert(99)
    SignalDatabase.messages.markAsSent(quoted)
    val reply = QuoteModel(99, recipients.self, "Revision 99", QuoteMissingState.None, null, null, QuoteModel.Type.NORMAL, null)
    val original = recipients.insertOutgoingMessage(
      OutgoingMessage(recipient = Recipient.resolved(contact), body = "Original", timestamp = 100, isSecure = true, quote = reply),
      thread
    )
    val writes = mutableListOf<Runnable>()
    val repository = DraftRepository(saveDraftsExecutor = { writes += it })
    val old = DraftTable.Drafts(listOf(
      DraftTable.Draft(DraftTable.Draft.TEXT, "Old text"),
      DraftTable.Draft(DraftTable.Draft.MESSAGE_EDIT, MessageId(original).serialize())
    ))
    repository.saveDrafts(thread, old)
    val replacement = replacementDraft("New unsent text", emptyList(), null, reply).toDrafts()
    assertEquals(Outcome.CANCELED, SendCancellation.cancel(record(original), replacement))

    // No view-model save or UI completion callback runs.
    assertNull(SignalDatabase.messages.getMessageRecordOrNull(original))
    val saved = SignalDatabase.drafts.getDrafts(thread)
    assertEquals("New unsent text", saved.getDraftOfType(DraftTable.Draft.TEXT)?.value)
    assertEquals(QuoteId(reply.id, reply.author).serialize(), saved.getDraftOfType(DraftTable.Draft.QUOTE)?.value)
    assertNull(saved.getDraftOfType(DraftTable.Draft.MESSAGE_EDIT))
    writes.single().run()
    val restored = restoreDraft().first as DraftRepository.ShareOrDraftData.SetQuote
    assertEquals("New unsent text", restored.draftText.toString())
    assertEquals(quoted, restored.quote.messageRecord.id)
  }

  @Test
  fun cancelingAnotherSendLeavesExistingEditDraftAlone() {
    val other = insert(100)
    val pending = insert(101)
    val edit = DraftTable.Draft(DraftTable.Draft.MESSAGE_EDIT, MessageId(other).serialize())
    SignalDatabase.drafts.replaceDrafts(thread, listOf(edit))
    assertEquals(Outcome.CANCELED, SendCancellation.cancel(record(pending)))
    assertEquals(edit.value, SignalDatabase.drafts.getDrafts(thread).single().value)
  }

  @Test
  fun cancelingEditRestoresConfirmedHistoryPinsQuotesAndReactions() {
    val original = insert(100)
    SignalDatabase.messages.markAsSent(original)
    val confirmed = insert(101, original)
    SignalDatabase.messages.markAsSent(confirmed)
    val quote = insert(102)
    db.execSQL("UPDATE message SET quote_id = 101, quote_author = ? WHERE _id = ?", arrayOf(recipients.self.serialize(), quote))
    db.execSQL("UPDATE message SET pinned_until = ?, pinned_at = 100 WHERE _id = ?", arrayOf(Long.MAX_VALUE, confirmed))
    SignalDatabase.reactions.addReaction(MessageId(confirmed), ReactionRecord("👍", contact, 101, 101))
    val edit = insert(103, confirmed)
    assertEquals(Outcome.CANCELED, SendCancellation.cancel(record(edit)))
    assertNull(SignalDatabase.messages.getMessageRecordOrNull(edit))
    assertNull(record(confirmed).latestRevisionId)
    assertEquals(MessageId(confirmed), record(original).latestRevisionId)
    assertEquals("Revision 101", record(confirmed).body)
    assertTrue(record(confirmed).isSent)
    assertEquals(Long.MAX_VALUE, record(confirmed).pinnedUntil)
    assertEquals(1, SignalDatabase.reactions.getReactions(MessageId(confirmed)).size)
    assertEquals(101L, record(quote).quote!!.id)
  }

  @Test
  fun replacementComposedBeforeCancellationTargetsConfirmedMessageOnWire() {
    val original = insert(100)
    SignalDatabase.messages.markAsSent(original)
    val pending = record(insert(101, original))
    val anchor = SendCancellation.editAnchor(pending)
    assertEquals(MessageId(original), anchor)
    val staleAttempt = checkNotNull(SendCancellation.beforeSend(pending.id))
    assertEquals(Outcome.CANCELED, SendCancellation.cancel(pending))

    val replacement = insert(102, anchor.id)
    assertEquals(Outcome.CHANGED, SendCancellation.cancel(pending))
    assertThrows(SendCancellation.Stopped::class.java) { staleAttempt() }
    SendCancellation.onAdded(pending.id)
    assertTrue(job(pending.id).run().isSuccess)
    assertNull(SignalDatabase.messages.getMessageRecordOrNull(pending.id))
    assertEquals(MessageId(replacement), record(original).latestRevisionId)
    assertEquals(original, SignalDatabase.messages.getOutgoingMessage(replacement).messageToEdit)

    // Intercept the real job just before transport. No credentials or remote service.
    val service = mockk<MessageService>()
    val request = slot<SendRequest<EnvelopeContent>>()
    every { AppDependencies.messageService } returns service
    every { recipients.signalStore.misc.isClientDeprecated } returns false
    every { recipients.signalStore.account.aciPreKeys.lastSignedPreKeyRotationTime } returns System.currentTimeMillis()
    every { recipients.signalStore.account.pniPreKeys.lastSignedPreKeyRotationTime } returns System.currentTimeMillis()
    every { RemoteConfig.defaultMaxBackoff } returns 60_000L
    coEvery { service.sendMessage(any(), any(), capture(request), any(), any()) } coAnswers {
      arg<() -> Unit>(4).invoke()
      MessageService.SendError.NetworkError(IOException()).left()
    }
    mockkStatic(RecipientUtil::class, SealedSenderAccessUtil::class)
    mockkStatic(OutgoingMessage::toDataMessage)
    try {
      every { RecipientUtil.shareProfileIfFirstSecureMessage(any()) } just runs
      every { SealedSenderAccessUtil.getSealedSenderAccessFor(any<Recipient>()) } returns mockk(relaxed = true)
      every { any<OutgoingMessage>().toDataMessage() } returns DataMessage(timestamp = 102).right()
      assertTrue(job(replacement).run().isRetry)
      val wire = request.captured.content.content.get().editMessage!!
      assertEquals(100L, wire.targetSentTimestamp)
      assertEquals(102L, wire.dataMessage!!.timestamp)
      assertTrue(record(replacement).isPending)
    } finally {
      unmockkStatic(OutgoingMessage::toDataMessage)
      unmockkStatic(RecipientUtil::class, SealedSenderAccessUtil::class)
    }
  }

  @Test
  fun replacementAfterCancellationUsesCurrentTipEvenWithStaleComposer() {
    val original = insert(100)
    SignalDatabase.messages.markAsSent(original)
    val pending = record(insert(101, original))
    assertEquals(Outcome.CANCELED, SendCancellation.cancel(pending))
    val replacement = insert(102, SendCancellation.editAnchor(pending).id)
    assertEquals(original, SignalDatabase.messages.getOutgoingMessage(replacement).messageToEdit)
    assertTrue(SendCancellation.beginDispatch(replacement))
    assertEquals(Outcome.UNCERTAIN, SendCancellation.cancel(record(replacement)))
    val later = insert(103, SendCancellation.editAnchor(record(replacement)).id)
    assertEquals(replacement, SignalDatabase.messages.getOutgoingMessage(later).messageToEdit)
  }

  @Test
  fun staleMenuCannotCancelLaterEditOrBreakChain() {
    val original = insert(100)
    SignalDatabase.messages.markAsSent(original)
    val first = record(insert(101, original))
    val latest = insert(102, first.id)
    assertEquals(Outcome.CHANGED, SendCancellation.cancel(first))
    assertEquals(MessageId(latest), record(first.id).latestRevisionId)
    assertEquals(first.id, SignalDatabase.messages.getOutgoingMessage(latest).messageToEdit)
    assertTrue(record(latest).isPending)
  }

  private fun attach(owner: Long) = AttachmentId(db.insert(AttachmentTable.TABLE_NAME, null, contentValuesOf(
    AttachmentTable.MESSAGE_ID to owner,
    AttachmentTable.TRANSFER_STATE to AttachmentTable.TRANSFER_PROGRESS_STARTED,
    AttachmentTable.CONTENT_TYPE to "application/pdf"
  )))

  @Test
  fun chatCancellationBetweenBroadcastsProtectsStoryUploadUntilItsCopyJobFinishes() {
    val source = attach(AttachmentTable.PREUPLOAD_MESSAGE_ID)
    val path = AppDependencies.application.cacheDir.resolve("shared-story-upload").absolutePath
    db.execSQL("UPDATE attachment SET data_file = ?, data_random = ? WHERE _id = ?", arrayOf(path, ByteArray(32), source.id))
    var destination: AttachmentId? = null
    SendCancellation.withBroadcastSources(setOf(source)) {
      val chat = insert(100)
      SignalDatabase.attachments.updateMessageId(listOf(source), chat, false)
      assertEquals(Outcome.CANCELED, SendCancellation.cancel(record(chat)))
      SignalDatabase.attachments.deleteAbandonedPreuploadedAttachments()
      assertEquals(AttachmentTable.PREUPLOAD_MESSAGE_ID, SignalDatabase.attachments.getMessageId(source))

      val story = recipients.insertOutgoingMessage(
        OutgoingMessage(recipient = Recipient.resolved(contact), body = "Story", timestamp = 101, isSecure = true, storyType = StoryType.STORY_WITH_REPLIES),
        thread
      )
      val copy = attach(story)
      destination = copy
      queue(AttachmentCopyJob.KEY, AttachmentCopyJob(source, listOf(copy)).serialize(), "story-copy")
    }
    SignalDatabase.attachments.deleteAbandonedPreuploadedAttachments()
    assertEquals(AttachmentTable.PREUPLOAD_MESSAGE_ID, SignalDatabase.attachments.getMessageId(source))
    val copy = checkNotNull(destination)
    assertTrue(AttachmentCopyJob(source, listOf(copy)).run().isSuccess)
    jobs.clear()
    SignalDatabase.attachments.deleteAbandonedPreuploadedAttachments()
    assertNull(SignalDatabase.attachments.getAttachment(source))
    assertEquals(path, SignalDatabase.attachments.getDataFilePath(copy))
  }

  @Test
  fun uploadSourceSurvivesCancellationAndAbandonedUploadSweep() {
    val id = insert(100)
    val next = insert(101)
    val source = attach(id)
    val privateFile = attach(id)
    val destination = attach(next)
    queue(AttachmentCopyJob.KEY, AttachmentCopyJob(source, listOf(destination)).serialize(), "copy")
    assertEquals(Outcome.CANCELED, SendCancellation.cancel(record(id)))
    SignalDatabase.attachments.deleteAbandonedPreuploadedAttachments()
    assertEquals(AttachmentTable.PREUPLOAD_MESSAGE_ID, SignalDatabase.attachments.getMessageId(source))
    assertEquals(next, SignalDatabase.attachments.getMessageId(destination))
    assertNull(SignalDatabase.attachments.getAttachment(privateFile))
    verify(exactly = 0) { manager.completeIfPending("copy") }
  }

  @Test
  fun primaryAcceptanceBeforeSyncWinsEvenWhileMessageStillPending() {
    val id = insert(100)
    val selected = record(id)
    assertTrue(SendCancellation.beginDispatch(id))
    SendCancellation.accepted(id)
    assertEquals(Outcome.RECEIVED, SendCancellation.cancel(selected))
    assertTrue(record(id).isPending)
    SignalDatabase.messages.markAsSent(id)
    assertEquals(Outcome.RECEIVED, SendCancellation.cancel(selected))
    assertFalse(SendCancellation.eligible(record(id)))
  }

  @Test
  fun lostResponseStopsAutomaticRetriesButAllowsLateSuccess() {
    val id = insert(100)
    val selected = record(id)
    checkNotNull(SendCancellation.beforeSend(id)).invoke()
    assertEquals(Outcome.UNCERTAIN, SendCancellation.cancel(selected))
    assertFalse(SendCancellation.beginDispatch(id))
    assertTrue(record(id).isFailed)
    SendCancellation.onAdded(id)
    assertTrue(record(id).isFailed)
    val saved = job(id)
    assertTrue(IndividualSendJobV2.Factory().create(saved.parameters, saved.serialize()).run().isSuccess)
    SendCancellation.accepted(id)
    SignalDatabase.messages.markAsSent(id)
    assertEquals(Outcome.RECEIVED, SendCancellation.cancel(selected))
    assertEquals(Outcome.RECEIVED, SendCancellation.confirmation(id))
    assertFalse(SendCancellation.beginDispatch(id))
    assertTrue(record(id).isSent)
  }

  @Test
  fun canceledRunningSendRetiresBackoffAndStartupRepairCannotResubmitIt() {
    val id = insert(100)
    val result = SendCancellation.runUnlessStopped(id) {
      assertTrue(SendCancellation.beginDispatch(id))
      assertEquals(Outcome.UNCERTAIN, SendCancellation.cancel(record(id)))
      Job.Result.retry(60_000)
    }
    assertTrue(result.isSuccess)
    assertTrue(SendCancellation.runUnlessStopped(id) { error("A stopped send was retried") }.isSuccess)
    val repair = RetryPendingSendSecondCheckJob(MessageId(id), Recipient.resolved(contact), false)
    assertTrue(repair.run().isSuccess)
    assertTrue(record(id).isFailed)
    assertFalse(SendCancellation.beginDispatch(id))
  }

  @Test
  fun canceledGroupLookupFailureReleasesDependenciesWithoutMaskingFatalErrors() {
    val group = recipients.createGroup(contact)
    val id = recipients.insertOutgoingMessage(group.recipientId, sentTimeMillis = 100)
    assertTrue(SendCancellation.runUnlessStopped(id) { Job.Result.failure() }.isFailure)
    val result = SendCancellation.runUnlessStopped(id) {
      assertEquals(Outcome.CANCELED, SendCancellation.cancel(record(id)))
      Job.Result.failure()
    }
    assertTrue(result.isSuccess)
    assertTrue(SendCancellation.finishAttempt(id, Job.Result.fatalFailure(IllegalStateException())).isFailure)
  }

  @Test
  fun partialGroupSuccessSurvivesBackoffAndStopsFurtherDispatch() {
    val other = recipients.createRecipient("Taylor")
    val group = recipients.createGroup(contact, other)
    val id = recipients.insertOutgoingMessage(group.recipientId, sentTimeMillis = 100)
    val targets = listOf(Recipient.resolved(contact), Recipient.resolved(other))
    assertTrue(SendCancellation.beginDispatch(id))
    SendCancellation.groupSuccess(id, 100, targets, setOf(contact))
    assertEquals(setOf(contact), SendCancellation.confirmedGroupRecipients(id, targets))
    assertTrue(SendCancellation.beginDispatch(id))
    assertEquals(Outcome.SOME_RECIPIENTS, SendCancellation.cancel(record(id)))
    assertFalse(SendCancellation.beginDispatch(id))
    assertTrue(record(id).isFailed)
  }

  @Test
  fun failedGroupSyncRetriesTranscriptWithAllConfirmedRecipientsAndNoPrimarySends() {
    val other = recipients.createRecipient("Taylor")
    val group = recipients.createGroup(contact, other)
    val targets = listOf(Recipient.resolved(contact), Recipient.resolved(other))
    val addresses = targets.map { SignalServiceAddress(it.requireServiceId()) }
    val id = recipients.insertOutgoingMessage(group.recipientId, sentTimeMillis = 100)
    val selected = record(id)
    assertTrue(SendCancellation.beginDispatch(id))
    val sender = mockk<SignalServiceMessageSender>()
    val groups = mockk<GroupTable>()
    every { groups.getGroup(group.groupId) } returns Optional.empty()
    every { groups.getOrCreateDistributionId(group.groupId) } returns mockk()
    every { SignalDatabase.groups } returns groups
    every { AppDependencies.signalServiceMessageSender } returns sender
    every { RemoteConfig.retryReceipts } returns false
    every { recipients.signalStore.internal.removeSenderKeyMinimum } returns false
    mockkStatic(GroupAdmission::class, SealedSenderAccessUtil::class, RecipientUtil::class)
    try {
      every { GroupAdmission.sendEpisode(group.groupId) } returns GroupAdmission.SendEpisode(null, null, null, false)
      every { SealedSenderAccessUtil.getSealedSenderCertificate() } returns mockk()
      every { SealedSenderAccessUtil.getAccessMapFor(targets, false) } returns targets.associate { it.id to Optional.empty() }
      every { RecipientUtil.toSignalServiceAddressesFromResolved(any(), targets) } returns addresses
      every { sender.sendDataMessage(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
        val listener = arg<PartialSendCompleteListener>(6)
        addresses.forEachIndexed { index, address ->
          listener.onPartialSendComplete(SendMessageResult.success(address, listOf(1), true, false, 1, Optional.empty()))
          assertEquals(if (index == 0) Outcome.SOME_RECIPIENTS else Outcome.RECEIVED, SendCancellation.confirmation(id))
        }
        throw IOException("Synthetic sync failure")
      }
      assertThrows(IOException::class.java) {
        GroupSendUtil.sendResendableDataMessage(
          AppDependencies.application, group.groupId, null, targets, false, ContentHint.RESENDABLE, MessageId(id),
          SignalServiceDataMessage.newBuilder().withTimestamp(100).build(), true, false, null, null
        )
      }
      assertEquals(Outcome.RECEIVED, SendCancellation.cancel(selected))
      assertFalse(record(id).isFailed)
      assertTrue(SendCancellation.beginDispatch(id))
      val confirmed = SendCancellation.confirmedGroupRecipients(id, targets)
      assertEquals(setOf(contact, other), confirmed)
      every { recipients.signalStore.account.isMultiDevice } returns true
      every { SealedSenderAccessUtil.getAccessMapFor(emptyList(), false) } returns emptyMap()
      every { RecipientUtil.toSignalServiceAddressesFromResolved(any(), emptyList()) } returns emptyList()
      lateinit var retryEvents: SignalServiceMessageSender.LegacyGroupEvents
      every { sender.sendDataMessage(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
        assertTrue(firstArg<List<SignalServiceAddress>>().isEmpty())
        retryEvents = arg(5)
        emptyList()
      }
      GroupSendUtil.sendResendableDataMessage(
        AppDependencies.application, group.groupId, null, targets.filterNot { it.id in confirmed }, false, ContentHint.RESENDABLE, MessageId(id),
        SignalServiceDataMessage.newBuilder().withTimestamp(100).build(), true, false, null, null
      )

      // Exercise the real private transcript builder without sending the encrypted envelope.
      val transcriptSender = SignalServiceMessageSender(
        mockk {
          every { credentialsProvider } returns mockk {
            every { aci } returns recipients.selfAci
            every { e164 } returns recipients.selfE164
            every { deviceId } returns 1
            every { pni } returns null
          }
        },
        mockk {
          every { aci() } returns mockk()
          every { pniOrNull() } returns null
        },
        mockk(), mockk(), mockk(), Optional.empty(), mockk(), 0, 0, { false }, mockk(), mockk()
      )
      val builder = SignalServiceMessageSender::class.java.getDeclaredMethod(
        "createGroupSentTranscriptContent", Content::class.java, Optional::class.java, Long::class.javaPrimitiveType,
        List::class.java, Boolean::class.javaPrimitiveType, SignalServiceMessageSender.SendEvents::class.java
      ).apply { isAccessible = true }
      val data = DataMessage(timestamp = 100)
      val edit = EditMessage(targetSentTimestamp = 99, dataMessage = data)
      for (content in listOf(Content(dataMessage = data), Content(editMessage = edit))) {
        val results = if (content.editMessage == null) emptyList() else listOf(SendMessageResult.success(addresses.first(), listOf(1), true, false, 1, Optional.empty()))
        val sync = builder.invoke(transcriptSender, content, Optional.empty<SignalServiceAddress>(), 100L, results, false, retryEvents) as Content
        val sent = sync.syncMessage!!.sent!!
        assertEquals(2, sent.unidentifiedStatus.size)
        assertEquals(targets.map { it.requireServiceId() }.toSet(), sent.serviceIdsToUnidentifiedStatus.keys)
        assertEquals(content.editMessage, sent.editMessage)
      }
    } finally {
      unmockkStatic(GroupAdmission::class, SealedSenderAccessUtil::class, RecipientUtil::class)
    }
  }

  @Test
  fun linkedLogResendCannotOutliveLocalDeletionOfAStoppedSend() {
    val id = insert(100)
    assertTrue(SendCancellation.beginDispatch(id))
    fun resend(timestamp: Long) = ResendMessageJob(contact, timestamp, Content(dataMessage = DataMessage(timestamp = timestamp)), ContentHint.RESENDABLE, true, null, null, id)
    fun linkedId(job: ResendMessageJob) = JsonJobData.deserialize(job.serialize()).getLongOrDefault("related_message_id", 0)
    val saved = resend(100)
    val bytes = saved.serialize()
    assertEquals(id, linkedId(saved))
    assertEquals(0L, linkedId(resend(101)))
    every { CollieFlags.cancelSending } returns false
    assertEquals(0L, linkedId(resend(100)))
    every { CollieFlags.cancelSending } returns true
    assertEquals(Outcome.UNCERTAIN, SendCancellation.cancel(record(id)))
    SignalDatabase.messages.deleteMessage(id, thread, updateThread = false)
    assertNull(SignalDatabase.messages.getMessageRecordOrNull(id))
    assertTrue(SendCancellation.stoppedResend(id, 100))
    assertTrue(ResendMessageJob.Factory().create(saved.parameters, bytes).run().isSuccess)
  }

  @Test
  fun runningLogResendRechecksCancellationAtTransport() {
    val id = insert(100)
    assertTrue(SendCancellation.beginDispatch(id))
    val resend = ResendMessageJob(contact, 100, Content(dataMessage = DataMessage(timestamp = 100)), ContentHint.RESENDABLE, true, null, null, id)
    val service = mockk<MessageService>()
    every { AppDependencies.messageService } returns service
    every { recipients.signalStore.internal.delayResends } returns false
    mockkStatic(SealedSenderAccessUtil::class)
    try {
      every { SealedSenderAccessUtil.getSealedSenderAccessFor(any<RecipientRecord>(), null) } returns null
      coEvery { service.sendMessage(any(), any(), any(), any(), any()) } coAnswers {
        assertEquals(Outcome.UNCERTAIN, SendCancellation.cancel(record(id)))
        arg<() -> Unit>(4).invoke()
        error("Logged payload passed the cancellation guard")
      }
      assertTrue(resend.run().isSuccess)
      assertTrue(SendCancellation.stopped(id))
    } finally {
      unmockkStatic(SealedSenderAccessUtil::class)
    }
  }

  @Test
  fun stoppedGroupRetryAndRestoredLogResendCannotBypassTheRevisionVeto() {
    val other = recipients.createRecipient("Taylor")
    val group = recipients.createGroup(contact, other)
    val id = recipients.insertOutgoingMessage(group.recipientId, sentTimeMillis = 100)
    val targets = listOf(Recipient.resolved(contact), Recipient.resolved(other))
    val saved = ResendMessageJob(contact, 100, Content(dataMessage = DataMessage(timestamp = 100)), ContentHint.RESENDABLE, true, null, null, id)
    val bytes = saved.serialize()
    assertTrue(SendCancellation.beginDispatch(id))
    SendCancellation.groupSuccess(id, 100, targets, setOf(contact))
    assertEquals(Outcome.SOME_RECIPIENTS, SendCancellation.cancel(record(id)))
    assertTrue(ResendMessageJob.Factory().create(saved.parameters, bytes).run().isSuccess)
    assertTrue(SendCancellation.stoppedResend(id, 100))
    assertEquals(0L, SendCancellation.trackedResendId(id, 101))
    assertFalse(SendCancellation.stoppedResend(0, 100))
    SendCancellation.resume(id)
    assertEquals(setOf(contact), SendCancellation.confirmedGroupRecipients(id, targets))
    SendCancellation.groupSuccess(id, 100, listOf(targets.last()), setOf(other))
    assertEquals(Outcome.RECEIVED, SendCancellation.confirmation(id))
  }

  @Test
  fun lateFullGroupResponseFinishesSentBookkeepingEvenIfSyncReturnedNoResults() {
    val other = recipients.createRecipient("Taylor")
    val group = recipients.createGroup(contact, other)
    val targets = listOf(Recipient.resolved(contact), Recipient.resolved(other))
    val id = recipients.insertOutgoingMessage(group.recipientId, sentTimeMillis = 100)
    assertTrue(SendCancellation.beginDispatch(id))
    assertEquals(Outcome.UNCERTAIN, SendCancellation.cancel(record(id)))
    SendCancellation.groupSuccess(id, 100, targets, setOf(contact, other))
    PushGroupSendJob.processGroupMessageResults(
      AppDependencies.application, id, record(id).threadId, Recipient.resolved(group.recipientId),
      SignalDatabase.messages.getOutgoingMessage(id), emptyList(), targets, emptyList(), mutableSetOf(), mutableSetOf()
    )
    assertEquals(Outcome.RECEIVED, SendCancellation.confirmation(id))
    assertTrue(record(id).isSent)
    assertTrue(SendCancellation.stopped(id))
  }

  @Test
  fun lateGroupResultOnlyLeavesUnconfirmedRecipientsForExplicitResend() {
    val other = recipients.createRecipient("Taylor")
    val group = recipients.createGroup(contact, other)
    val id = recipients.insertOutgoingMessage(group.recipientId, sentTimeMillis = 100)
    val first = Recipient.resolved(contact)
    val success = SendMessageResult.success(SignalServiceAddress(first.requireServiceId()), listOf(1), true, false, 1, Optional.empty())
    assertTrue(SendCancellation.beginDispatch(id))
    assertEquals(Outcome.UNCERTAIN, SendCancellation.cancel(record(id)))
    PushGroupSendJob.processGroupMessageResults(
      AppDependencies.application, id, record(id).threadId, Recipient.resolved(group.recipientId),
      SignalDatabase.messages.getOutgoingMessage(id), listOf(success), listOf(first, Recipient.resolved(other)),
      emptyList(), mutableSetOf(), mutableSetOf()
    )
    assertEquals(Outcome.SOME_RECIPIENTS, SendCancellation.confirmation(id))
    assertEquals(listOf(other), record(id).networkFailures.map { it.recipientId })
    assertFalse(SendCancellation.beginDispatch(id))
    assertTrue(record(id).isFailed)
  }

  @Test
  fun noDeviceSuccessIsNotServerConfirmation() {
    val address = SignalServiceAddress(Recipient.resolved(contact).requireServiceId())
    val skipped = SendMessageResult.success(address, emptyList(), false, false, 0, Optional.empty())
    assertFalse(SendCancellation.hasServerResponse(skipped))
  }

  @Test
  fun oldRowsAndUnconfirmedSentFlagsNeverClaimServerAcceptance() {
    val id = insert(100)
    db.execSQL("UPDATE message SET message_extras = NULL WHERE _id = ?", arrayOf(id))
    assertFalse(SendCancellation.eligible(record(id)))
    assertEquals(Outcome.CHANGED, SendCancellation.cancel(record(id)))
    assertTrue(SendCancellation.beginDispatch(id))
    assertTrue(record(id).isPending)
    val selected = record(insert(101))
    SignalDatabase.messages.markAsSent(selected.id)
    assertEquals(Outcome.CHANGED, SendCancellation.cancel(selected))
  }

  @Test
  fun incomingLinkedScheduledAndStableMessagesAreIneligible() {
    assertFalse(SendCancellation.eligible(record(MessageTestHelper.insertIncoming(from = contact, sentTimeMillis = 99))))
    val id = insert(100)
    db.execSQL("UPDATE message SET source_kind = ? WHERE _id = ?", arrayOf(MessageSourceKind.SYNCED_SENT_TRANSCRIPT.databaseValue, id))
    assertFalse(SendCancellation.eligible(record(id)))
    db.execSQL("UPDATE message SET source_kind = 0, scheduled_date = 200 WHERE _id = ?", arrayOf(id))
    assertFalse(SendCancellation.eligible(record(id)))
    val pending = record(insert(101))
    every { CollieFlags.cancelSending } returns false
    assertFalse(SendCancellation.eligible(pending))
    assertEquals(Outcome.CHANGED, SendCancellation.cancel(pending))
    assertNull(SendCancellation.beforeSend(pending.id))
  }
}
