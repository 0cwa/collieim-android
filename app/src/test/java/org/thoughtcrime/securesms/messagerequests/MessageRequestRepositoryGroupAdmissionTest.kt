/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messagerequests

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.Result
import org.signal.core.util.groups.GroupChangeBusyException
import org.signal.core.util.groups.GroupNotAMemberException
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroup
import org.thoughtcrime.securesms.conversation.v2.groups.GroupStateRefreshThrottle
import org.thoughtcrime.securesms.database.GroupTable
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.RecipientDatabaseTestUtils
import org.thoughtcrime.securesms.database.RecipientTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.GroupRecord
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.groups.GroupManager
import org.thoughtcrime.securesms.groups.ui.GroupChangeFailureReason
import org.thoughtcrime.securesms.groups.v2.admission.GroupAdmission
import org.thoughtcrime.securesms.groups.v2.processing.GroupsV2StateProcessor
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.recipients.RecipientUtil
import java.io.IOException
import java.util.Optional

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class MessageRequestRepositoryGroupAdmissionTest {

  private val threadId = 42L
  private val recipientId = RecipientId.from(77)
  private val masterKey = GroupMasterKey(ByteArray(32) { 7 })
  private val groupId = GroupId.v2(masterKey)

  private val groups = mockk<GroupTable>()
  private val messages = mockk<MessageTable>()
  private val groupRecord = mockk<GroupRecord>()
  private val v2Properties = mockk<GroupTable.V2GroupProperties>()
  private val selfRecipient = mockk<Recipient>()

  private lateinit var repository: MessageRequestRepository

  @Before
  fun setUp() {
    mockkObject(CollieFlags)
    every { CollieFlags.groupAdmission } returns true

    mockkObject(SignalDatabase)
    mockkStatic(SignalDatabase::class)
    every { SignalDatabase.groups } returns groups
    every { SignalDatabase.messages } returns messages
    every { messages.hasReportSpamMessage(any()) } returns false
    every { messages.getOutgoingSecureMessageCount(any()) } returns 0

    mockkStatic(GroupAdmission::class)
    every { GroupAdmission.isHeld(any<Recipient>()) } returns false
    every { GroupAdmission.isHeld(any<GroupId.V2>()) } returns false
    every { GroupAdmission.consentToken(any()) } returns null

    mockkStatic(GroupStateRefreshThrottle::class)
    every { GroupStateRefreshThrottle.clear(any()) } just runs

    mockkStatic(GroupManager::class)
    every { GroupManager.updateGroupFromServer(any(), any(), any(), any()) } just runs
    every { GroupManager.forceSanityUpdateFromServer(any(), any(), any()) } just runs

    mockkStatic(RecipientUtil::class)
    every { RecipientUtil.isMessageRequestAccepted(any<Long>()) } returns false

    mockkObject(Recipient)
    mockkStatic(Recipient::class)
    every { Recipient.self() } returns selfRecipient

    every { groups.getGroup(recipientId) } returns Optional.of(groupRecord)
    every { groups.getGroup(groupId) } returns Optional.of(groupRecord)
    every { groupRecord.memberLevel(selfRecipient) } returns GroupTable.MemberLevel.FULL_MEMBER
    every { groupRecord.hasV2GroupProperties } returns true
    every { groupRecord.isTerminated } returns false
    every { groupRecord.requireV2GroupProperties() } returns v2Properties
    every { v2Properties.groupMasterKey } returns masterKey
    every { v2Properties.decryptedGroup } returns DecryptedGroup(revision = 5)

    repository = MessageRequestRepository(
      ApplicationProvider.getApplicationContext<Application>(),
      Runnable::run
    )
  }

  @After
  fun tearDown() {
    unmockkAll()
  }

  @Test
  fun `derived state flags only trigger for held GV2 states`() {
    val checkingAdd = MessageRequestState(MessageRequestState.State.GROUP_V2_ADD, false, null, true)
    assertThat(checkingAdd.isGroupAdmissionChecking).isTrue()
    assertThat(checkingAdd.isGroupAdmissionReview).isFalse()

    val reviewAdd = MessageRequestState(MessageRequestState.State.GROUP_V2_ADD, false, "token-1", true)
    assertThat(reviewAdd.isGroupAdmissionChecking).isFalse()
    assertThat(reviewAdd.isGroupAdmissionReview).isTrue()

    val checkingInvite = MessageRequestState(MessageRequestState.State.GROUP_V2_INVITE, false, null, true)
    assertThat(checkingInvite.isGroupAdmissionChecking).isTrue()
    assertThat(checkingInvite.isGroupAdmissionReview).isFalse()

    val reviewInvite = MessageRequestState(MessageRequestState.State.GROUP_V2_INVITE, false, "token-2", true)
    assertThat(reviewInvite.isGroupAdmissionChecking).isFalse()
    assertThat(reviewInvite.isGroupAdmissionReview).isTrue()

    val blocked = MessageRequestState(MessageRequestState.State.BLOCKED_GROUP, false, null, true)
    assertThat(blocked.isGroupAdmissionChecking).isFalse()
    assertThat(blocked.isGroupAdmissionReview).isFalse()

    val normal = MessageRequestState(MessageRequestState.State.GROUP_V2_ADD, false, null, false)
    assertThat(normal.isGroupAdmissionChecking).isFalse()
    assertThat(normal.isGroupAdmissionReview).isFalse()
  }

  @Test
  fun `held GV2 add with null consent token reports checking state`() {
    val recipient = gv2Recipient()
    every { GroupAdmission.isHeld(recipient) } returns true
    every { GroupAdmission.consentToken(groupId) } returns null

    val state = repository.getMessageRequestState(recipient, threadId)

    assertThat(state.state).isEqualTo(MessageRequestState.State.GROUP_V2_ADD)
    assertThat(state.consentToken).isNull()
    assertThat(state.isGroupAdmissionHeld).isTrue()
    assertThat(state.isGroupAdmissionChecking).isTrue()
    assertThat(state.isGroupAdmissionReview).isFalse()
  }

  @Test
  fun `held GV2 add with consent token reports review state`() {
    val recipient = gv2Recipient()
    every { GroupAdmission.isHeld(recipient) } returns true
    every { GroupAdmission.consentToken(groupId) } returns "acct/gen/member:5"

    val state = repository.getMessageRequestState(recipient, threadId)

    assertThat(state.state).isEqualTo(MessageRequestState.State.GROUP_V2_ADD)
    assertThat(state.consentToken).isEqualTo("acct/gen/member:5")
    assertThat(state.isGroupAdmissionHeld).isTrue()
    assertThat(state.isGroupAdmissionChecking).isFalse()
    assertThat(state.isGroupAdmissionReview).isTrue()
  }

  @Test
  fun `held GV2 invite reports checking when token null and review when token present`() {
    val recipient = gv2Recipient()
    every { groupRecord.memberLevel(selfRecipient) } returns GroupTable.MemberLevel.PENDING_MEMBER
    every { GroupAdmission.isHeld(recipient) } returns true
    every { GroupAdmission.consentToken(groupId) } returns null

    val checking = repository.getMessageRequestState(recipient, threadId)
    assertThat(checking.state).isEqualTo(MessageRequestState.State.GROUP_V2_INVITE)
    assertThat(checking.isGroupAdmissionChecking).isTrue()
    assertThat(checking.isGroupAdmissionReview).isFalse()

    every { GroupAdmission.consentToken(groupId) } returns "acct/gen/invite:1"
    val review = repository.getMessageRequestState(recipient, threadId)
    assertThat(review.state).isEqualTo(MessageRequestState.State.GROUP_V2_INVITE)
    assertThat(review.isGroupAdmissionChecking).isFalse()
    assertThat(review.isGroupAdmissionReview).isTrue()
  }

  @Test
  fun `normal unheld GV2 group keeps held UI flags false`() {
    val recipient = gv2Recipient()
    every { GroupAdmission.isHeld(recipient) } returns false
    every { GroupAdmission.consentToken(groupId) } returns null

    val state = repository.getMessageRequestState(recipient, threadId)

    assertThat(state.state).isEqualTo(MessageRequestState.State.GROUP_V2_ADD)
    assertThat(state.isGroupAdmissionHeld).isFalse()
    assertThat(state.isGroupAdmissionChecking).isFalse()
    assertThat(state.isGroupAdmissionReview).isFalse()
  }

  @Test
  fun `blocked GV2 group returns BLOCKED_GROUP even when held`() {
    val recipient = gv2Recipient(blocked = true)
    every { GroupAdmission.isHeld(recipient) } returns true
    every { GroupAdmission.consentToken(groupId) } returns null

    val state = repository.getMessageRequestState(recipient, threadId)

    assertThat(state.state).isEqualTo(MessageRequestState.State.BLOCKED_GROUP)
    assertThat(state.isBlocked).isTrue()
    assertThat(state.isGroupAdmissionChecking).isFalse()
    assertThat(state.isGroupAdmissionReview).isFalse()
  }

  @Test
  fun `held requesting member returns NONE so cancel request banner remains visible`() {
    val recipient = gv2Recipient()
    every { groupRecord.memberLevel(selfRecipient) } returns GroupTable.MemberLevel.REQUESTING_MEMBER
    every { GroupAdmission.isHeld(recipient) } returns true
    every { GroupAdmission.consentToken(groupId) } returns null

    val state = repository.getMessageRequestState(recipient, threadId)

    assertThat(state).isEqualTo(MessageRequestState.NONE)
  }

  @Test
  fun `CollieFlags groupAdmission false hides held UI state while keeping hold enforced`() {
    val recipient = gv2Recipient()
    every { CollieFlags.groupAdmission } returns false
    every { GroupAdmission.isHeld(recipient) } returns true
    every { RecipientUtil.isMessageRequestAccepted(threadId) } returns true

    val state = repository.getMessageRequestState(recipient, threadId)

    assertThat(state.state).isEqualTo(MessageRequestState.State.GROUP_V2_ADD)
    assertThat(state.isGroupAdmissionHeld).isFalse()
    assertThat(state.isGroupAdmissionChecking).isFalse()
    assertThat(state.isGroupAdmissionReview).isFalse()
  }

  @Test
  fun `refreshGroupAdmission uses updateGroupFromServer for placeholder and skips sanity when token resolves`() {
    val recipient = gv2Recipient()
    every { Recipient.resolved(recipientId) } returns recipient
    every { v2Properties.decryptedGroup } returns DecryptedGroup(revision = GroupsV2StateProcessor.RESTORE_PLACEHOLDER_REVISION)
    every { GroupAdmission.isHeld(groupId) } returns true
    every { GroupAdmission.consentToken(groupId) } returns "acct/gen/member:5"

    val result = repository.refreshGroupAdmission(recipientId).blockingGet()

    assertThat(result).isEqualTo(Result.success(Unit))
    verify(exactly = 1) { GroupStateRefreshThrottle.clear(groupId) }
    verify(exactly = 1) { GroupManager.updateGroupFromServer(any(), masterKey, GroupsV2StateProcessor.LATEST, any()) }
    verify(exactly = 0) { GroupManager.forceSanityUpdateFromServer(any(), any(), any()) }
  }

  @Test
  fun `refreshGroupAdmission falls back to forceSanityUpdateFromServer when token remains null after update`() {
    val recipient = gv2Recipient()
    every { Recipient.resolved(recipientId) } returns recipient
    every { v2Properties.decryptedGroup } returns DecryptedGroup(revision = 5, needsServerSnapshot = true)
    every { GroupAdmission.isHeld(groupId) } returns true
    every { GroupAdmission.consentToken(groupId) } returns null

    val result = repository.refreshGroupAdmission(recipientId).blockingGet()

    assertThat(result).isEqualTo(Result.success(Unit))
    verify(exactly = 1) { GroupStateRefreshThrottle.clear(groupId) }
    verify(exactly = 1) { GroupManager.updateGroupFromServer(any(), masterKey, GroupsV2StateProcessor.LATEST, any()) }
    verify(exactly = 1) { GroupManager.forceSanityUpdateFromServer(any(), masterKey, any()) }
  }

  @Test
  fun `refreshGroupAdmission uses forceSanityUpdateFromServer for normal local state`() {
    val recipient = gv2Recipient()
    every { Recipient.resolved(recipientId) } returns recipient
    every { v2Properties.decryptedGroup } returns DecryptedGroup(revision = 5)

    val result = repository.refreshGroupAdmission(recipientId).blockingGet()

    assertThat(result).isEqualTo(Result.success(Unit))
    verify(exactly = 1) { GroupStateRefreshThrottle.clear(groupId) }
    verify(exactly = 1) { GroupManager.forceSanityUpdateFromServer(any(), masterKey, any()) }
    verify(exactly = 0) { GroupManager.updateGroupFromServer(any(), any(), any(), any()) }
  }

  @Test
  fun `refreshGroupAdmission reconciles local membership on GroupNotAMemberException`() {
    val recipient = gv2Recipient()
    every { Recipient.resolved(recipientId) } returns recipient
    every { v2Properties.decryptedGroup } returns DecryptedGroup(revision = 5)
    every { GroupManager.forceSanityUpdateFromServer(any(), masterKey, any()) } throws GroupNotAMemberException()
    every { GroupManager.updateGroupFromServer(any(), masterKey, GroupsV2StateProcessor.LATEST, any()) } throws GroupNotAMemberException()

    val result = repository.refreshGroupAdmission(recipientId).blockingGet()

    assertThat(result).isEqualTo(Result.failure(GroupChangeFailureReason.NOT_A_MEMBER))
    verify(exactly = 1) { GroupManager.forceSanityUpdateFromServer(any(), masterKey, any()) }
    verify(exactly = 1) { GroupManager.updateGroupFromServer(any(), masterKey, GroupsV2StateProcessor.LATEST, any()) }
  }

  @Test
  fun `refreshGroupAdmission maps network and busy errors`() {
    val recipient = gv2Recipient()
    every { Recipient.resolved(recipientId) } returns recipient
    every { v2Properties.decryptedGroup } returns DecryptedGroup(revision = 5)

    every { GroupManager.forceSanityUpdateFromServer(any(), masterKey, any()) } throws IOException("offline")
    assertThat(repository.refreshGroupAdmission(recipientId).blockingGet())
      .isEqualTo(Result.failure(GroupChangeFailureReason.NETWORK))

    every { GroupManager.forceSanityUpdateFromServer(any(), masterKey, any()) } throws GroupChangeBusyException("busy")
    assertThat(repository.refreshGroupAdmission(recipientId).blockingGet())
      .isEqualTo(Result.failure(GroupChangeFailureReason.BUSY))
  }

  @Test
  fun `refreshGroupAdmission rejects blocked group without calling server`() {
    val recipient = gv2Recipient(blocked = true)
    every { Recipient.resolved(recipientId) } returns recipient

    val result = repository.refreshGroupAdmission(recipientId).blockingGet()

    assertThat(result).isEqualTo(Result.failure(GroupChangeFailureReason.OTHER))
    verify(exactly = 0) { GroupManager.updateGroupFromServer(any(), any(), any(), any()) }
    verify(exactly = 0) { GroupManager.forceSanityUpdateFromServer(any(), any(), any()) }
  }

  private fun gv2Recipient(blocked: Boolean = false): Recipient {
    return RecipientDatabaseTestUtils.createRecipient(
      resolved = true,
      recipientId = recipientId,
      groupId = groupId,
      groupType = RecipientTable.RecipientType.GV2,
      blocked = blocked
    )
  }
}
