/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.notifications.connected

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.thoughtcrime.securesms.keyvalue.AndroidAutoValues

class ConnectedDeviceNotificationPolicyTest {

  @Before
  fun setUp() {
    NotificationActionGuard.resetForTesting()
  }

  @After
  fun tearDown() {
    NotificationActionGuard.resetForTesting()
  }

  private fun baseConversation(
    threadId: Long = 10L,
    isArchived: Boolean = false,
    isMessageRequestUnaccepted: Boolean = false,
    isBlocked: Boolean = false,
    isAnnouncementNonAdmin: Boolean = false,
    chatDisappearingTimerSeconds: Int = 0
  ) = ConversationPolicyContext(
    threadId = threadId,
    isArchived = isArchived,
    isMessageRequestUnaccepted = isMessageRequestUnaccepted,
    isBlocked = isBlocked,
    isAnnouncementNonAdmin = isAnnouncementNonAdmin,
    chatDisappearingTimerSeconds = chatDisappearingTimerSeconds
  )

  private fun msg(
    id: Long,
    isDisappearingMessage: Boolean = false,
    hasDisappearingExpiry: Boolean = false,
    isViewOnce: Boolean = false,
    hasVoiceTranscript: Boolean = false,
    isEphemeralEvent: Boolean = false,
    hasQuotedSensitiveContent: Boolean = false,
    isReaction: Boolean = false,
    canReply: Boolean = true
  ) = MessagePolicyContext(
    id = id,
    timestamp = 1_000L + id,
    isReaction = isReaction,
    isDisappearingMessage = isDisappearingMessage,
    hasDisappearingExpiry = hasDisappearingExpiry,
    isViewOnce = isViewOnce,
    hasVoiceTranscript = hasVoiceTranscript,
    isEphemeralEvent = isEphemeralEvent,
    hasQuotedSensitiveContent = hasQuotedSensitiveContent,
    canReply = canReply
  )

  private fun consentedFullSettings(
    allowVoiceReplies: Boolean = true,
    alwaysWithholdExcluded: Boolean = false,
    suppressWatchBridgingForExcluded: Boolean = true
  ) = ConnectedDevicePolicySettings(
    connectedMode = ConnectedDeviceExposureMode.NAME_AND_MESSAGE,
    allowVoiceReplies = allowVoiceReplies,
    alwaysWithholdExcluded = alwaysWithholdExcluded,
    suppressWatchBridgingForExcluded = suppressWatchBridgingForExcluded,
    accountDisclosureConsent = true
  )

  @Test
  fun stableFlagDisabledLeavesBehaviorUnchanged() {
    val decision = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = false,
      projectionState = ProjectionState.CONNECTED,
      passphraseLocked = false,
      screenLocked = false,
      globalPrivacy = GlobalNotificationPrivacy.ALL,
      settings = ConnectedDevicePolicySettings(),
      accountRevoked = false,
      conversation = baseConversation(isArchived = true),
      items = listOf(msg(1L, isViewOnce = true))
    )

    assertFalse(decision.policyApplied)
    assertEquals(VisibleFields.NAME_AND_MESSAGE, decision.visibility)
    assertTrue(decision.allowReply)
    assertTrue(decision.allowMarkAsRead)
    assertEquals(listOf(1L), decision.eligibleItemIds)
  }

  @Test
  fun connectedDefaultHidesDetailsAndBlocksActions() {
    val decision = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = true,
      projectionState = ProjectionState.CONNECTED,
      passphraseLocked = false,
      screenLocked = false,
      globalPrivacy = GlobalNotificationPrivacy.ALL,
      settings = ConnectedDevicePolicySettings(),
      accountRevoked = false,
      conversation = baseConversation(),
      items = listOf(msg(1L))
    )

    assertTrue(decision.policyApplied)
    assertEquals(VisibleFields.NONE, decision.visibility)
    assertFalse(decision.allowReply)
    assertFalse(decision.allowMarkAsRead)
  }

  @Test
  fun indeterminateProjectionFailsClosedToConnectedRestriction() {
    val decision = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = true,
      projectionState = ProjectionState.INDETERMINATE,
      passphraseLocked = false,
      screenLocked = false,
      globalPrivacy = GlobalNotificationPrivacy.ALL,
      settings = ConnectedDevicePolicySettings(connectedMode = ConnectedDeviceExposureMode.HIDE_DETAILS),
      accountRevoked = false,
      conversation = baseConversation(),
      items = listOf(msg(1L))
    )

    assertEquals(VisibleFields.NONE, decision.visibility)
    assertFalse(decision.allowReply)
    assertFalse(decision.allowMarkAsRead)
  }

  @Test
  fun unavailableHostOnFossPhoneLeavesOrdinaryNotificationsAlone() {
    val decision = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = true,
      projectionState = ProjectionState.UNAVAILABLE,
      passphraseLocked = false,
      screenLocked = false,
      globalPrivacy = GlobalNotificationPrivacy.ALL,
      settings = ConnectedDevicePolicySettings(),
      accountRevoked = false,
      conversation = baseConversation(),
      items = listOf(msg(1L))
    )

    assertFalse(decision.policyApplied)
    assertEquals(VisibleFields.NAME_AND_MESSAGE, decision.visibility)
    assertTrue(decision.allowReply)
    assertTrue(decision.allowMarkAsRead)
  }

  @Test
  fun missingPerAccountConsentBlocksDisclosureEvenWhenModeIsFull() {
    val decision = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = true,
      projectionState = ProjectionState.CONNECTED,
      passphraseLocked = false,
      screenLocked = false,
      globalPrivacy = GlobalNotificationPrivacy.ALL,
      settings = ConnectedDevicePolicySettings(
        connectedMode = ConnectedDeviceExposureMode.NAME_AND_MESSAGE,
        accountDisclosureConsent = false
      ),
      accountRevoked = false,
      conversation = baseConversation(),
      items = listOf(msg(1L))
    )

    assertEquals(VisibleFields.NONE, decision.visibility)
    assertFalse(decision.allowReply)
    assertFalse(decision.allowMarkAsRead)
  }

  @Test
  fun globalNotificationPrivacyCapsConnectedMode() {
    val decision = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = true,
      projectionState = ProjectionState.CONNECTED,
      passphraseLocked = false,
      screenLocked = false,
      globalPrivacy = GlobalNotificationPrivacy.CONTACT_ONLY,
      settings = consentedFullSettings(),
      accountRevoked = false,
      conversation = baseConversation(),
      items = listOf(msg(1L))
    )

    assertEquals(VisibleFields.SENDER_ONLY, decision.visibility)
    assertFalse(decision.allowReply)
    assertFalse(decision.allowMarkAsRead)
  }

  @Test
  fun biometricScreenLockAndPassphraseLockBlockConnectedExposureAndActions() {
    val screenLocked = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = true,
      projectionState = ProjectionState.CONNECTED,
      passphraseLocked = false,
      screenLocked = true,
      globalPrivacy = GlobalNotificationPrivacy.ALL,
      settings = consentedFullSettings(),
      accountRevoked = false,
      conversation = baseConversation(),
      items = listOf(msg(1L))
    )
    assertEquals(VisibleFields.NONE, screenLocked.visibility)
    assertFalse(screenLocked.allowReply)
    assertFalse(screenLocked.allowMarkAsRead)

    val passphraseLocked = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = true,
      projectionState = ProjectionState.CONNECTED,
      passphraseLocked = true,
      screenLocked = false,
      globalPrivacy = GlobalNotificationPrivacy.ALL,
      settings = consentedFullSettings(),
      accountRevoked = false,
      conversation = baseConversation(),
      items = listOf(msg(1L))
    )
    assertEquals(VisibleFields.NONE, passphraseLocked.visibility)
    assertFalse(passphraseLocked.allowReply)
    assertFalse(passphraseLocked.allowMarkAsRead)
  }

  @Test
  fun mixedAllowedAndExcludedMessagesExposeOnlyAllowedSubsetAndMarkLocalOnly() {
    val decision = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = true,
      projectionState = ProjectionState.CONNECTED,
      passphraseLocked = false,
      screenLocked = false,
      globalPrivacy = GlobalNotificationPrivacy.ALL,
      settings = consentedFullSettings(),
      accountRevoked = false,
      conversation = baseConversation(),
      items = listOf(
        msg(1L),
        msg(2L, isDisappearingMessage = true),
        msg(3L, isViewOnce = true),
        msg(4L, hasVoiceTranscript = true),
        msg(5L, isEphemeralEvent = true),
        msg(6L, hasQuotedSensitiveContent = true),
        msg(7L)
      )
    )

    assertEquals(VisibleFields.NAME_AND_MESSAGE, decision.visibility)
    assertEquals(listOf(1L, 7L), decision.eligibleItemIds)
    assertEquals(setOf(2L, 3L, 4L, 5L, 6L), decision.excludedItemIds)
    assertTrue(decision.localOnly)
    assertTrue(decision.allowMarkAsRead)
    assertTrue(decision.allowReply)
  }

  @Test
  fun allExcludedItemsDropVisibilityToNoneWhenAlwaysWithholdIsEnabledEvenWhileDisconnected() {
    val decision = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = true,
      projectionState = ProjectionState.DISCONNECTED,
      passphraseLocked = false,
      screenLocked = false,
      globalPrivacy = GlobalNotificationPrivacy.ALL,
      settings = consentedFullSettings(alwaysWithholdExcluded = true),
      accountRevoked = false,
      conversation = baseConversation(chatDisappearingTimerSeconds = 300),
      items = listOf(msg(10L), msg(11L))
    )

    assertTrue(decision.policyApplied)
    assertEquals(VisibleFields.NONE, decision.visibility)
    assertTrue(decision.localOnly)
    assertFalse(decision.allowMarkAsRead)
    assertFalse(decision.allowReply)
    assertTrue(decision.eligibleItemIds.isEmpty())
  }

  @Test
  fun summaryNeverIncludesExcludedThreadsInMarkAllAsRead() {
    val allowedConv = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = true,
      projectionState = ProjectionState.CONNECTED,
      passphraseLocked = false,
      screenLocked = false,
      globalPrivacy = GlobalNotificationPrivacy.ALL,
      settings = consentedFullSettings(),
      accountRevoked = false,
      conversation = baseConversation(threadId = 1L),
      items = listOf(msg(100L))
    )
    val excludedConv = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = true,
      projectionState = ProjectionState.CONNECTED,
      passphraseLocked = false,
      screenLocked = false,
      globalPrivacy = GlobalNotificationPrivacy.ALL,
      settings = consentedFullSettings(),
      accountRevoked = false,
      conversation = baseConversation(threadId = 2L, isArchived = true),
      items = listOf(msg(200L))
    )

    val summary = ConnectedDeviceNotificationPolicy.evaluateSummary(
      flagEnabled = true,
      decisions = listOf(allowedConv, excludedConv)
    )

    assertEquals(VisibleFields.NONE, summary.visibility)
    assertFalse(summary.allowMarkAllAsRead)
    assertEquals(listOf(1L), summary.eligibleThreadIds)
    assertEquals(setOf(2L), summary.excludedThreadIds)
  }

  @Test
  fun actionGuardRejectsDuplicatePolicyChangeLockAndSimulatedRevocation() {
    val decision = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = true,
      projectionState = ProjectionState.CONNECTED,
      passphraseLocked = false,
      screenLocked = false,
      globalPrivacy = GlobalNotificationPrivacy.ALL,
      settings = consentedFullSettings(),
      accountRevoked = false,
      conversation = baseConversation(threadId = 42L),
      items = listOf(msg(1L), msg(2L))
    )

    val rev = AndroidAutoValues.policyRevision
    val replyToken = NotificationActionGuard.issueSingleThreadGrant(
      kind = NotificationActionKind.REPLY,
      threadId = 42L,
      eligibleMessageIds = listOf(1L, 2L),
      policyRevision = rev
    )
    assertNotNull(replyToken)

    // First delivery succeeds and returns only the bounded offered subset (excluding newer message 3L).
    val first = NotificationActionGuard.validateAndConsume(
      token = replyToken,
      kind = NotificationActionKind.REPLY,
      threadId = 42L,
      passphraseLocked = false,
      screenLocked = false,
      currentDecision = decision.copy(eligibleItemIds = listOf(1L, 2L, 3L)),
      currentPolicyRevision = rev
    )
    assertEquals(ActionExecutionDecision.Allow(listOf(1L, 2L)), first)

    // Duplicate delivery of the same reply token is rejected.
    val duplicate = NotificationActionGuard.validateAndConsume(
      token = replyToken,
      kind = NotificationActionKind.REPLY,
      threadId = 42L,
      passphraseLocked = false,
      screenLocked = false,
      currentDecision = decision,
      currentPolicyRevision = rev
    )
    assertEquals(ActionExecutionDecision.Reject(ActionRejectionReason.TOKEN_UNKNOWN_OR_EXPIRED), duplicate)

    // Simulated revocation immediately invalidates outstanding grants and blocks new grants.
    val readToken = NotificationActionGuard.issueSingleThreadGrant(
      kind = NotificationActionKind.MARK_READ,
      threadId = 42L,
      eligibleMessageIds = listOf(1L),
      policyRevision = rev
    )
    assertNotNull(readToken)

    NotificationActionGuard.markAccountRevoked()

    val afterRevoke = NotificationActionGuard.validateAndConsume(
      token = readToken,
      kind = NotificationActionKind.MARK_READ,
      threadId = 42L,
      passphraseLocked = false,
      screenLocked = false,
      currentDecision = decision,
      currentPolicyRevision = AndroidAutoValues.policyRevision
    )
    assertEquals(ActionExecutionDecision.Reject(ActionRejectionReason.ACCOUNT_REVOKED), afterRevoke)
    assertNull(
      NotificationActionGuard.issueSingleThreadGrant(
        kind = NotificationActionKind.REPLY,
        threadId = 42L,
        eligibleMessageIds = listOf(1L)
      )
    )
  }

  @Test
  fun multiThreadSummaryMarkReadAllowsEachOfferedThreadOnce() {
    val rev = AndroidAutoValues.policyRevision
    val token = NotificationActionGuard.issueMultiThreadGrant(
      kind = NotificationActionKind.MARK_READ,
      threadIdsToMessageIds = mapOf(1L to listOf(10L), 2L to listOf(20L, 21L)),
      policyRevision = rev
    )
    assertNotNull(token)

    val decision1 = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = true,
      projectionState = ProjectionState.CONNECTED,
      passphraseLocked = false,
      screenLocked = false,
      globalPrivacy = GlobalNotificationPrivacy.ALL,
      settings = consentedFullSettings(),
      accountRevoked = false,
      conversation = baseConversation(threadId = 1L),
      items = listOf(msg(10L))
    )
    val decision2 = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = true,
      projectionState = ProjectionState.CONNECTED,
      passphraseLocked = false,
      screenLocked = false,
      globalPrivacy = GlobalNotificationPrivacy.ALL,
      settings = consentedFullSettings(),
      accountRevoked = false,
      conversation = baseConversation(threadId = 2L),
      items = listOf(msg(20L), msg(21L))
    )

    assertEquals(
      ActionExecutionDecision.Allow(listOf(10L)),
      NotificationActionGuard.validateAndConsume(token, NotificationActionKind.MARK_READ, 1L, false, false, decision1, rev)
    )
    assertEquals(
      ActionExecutionDecision.Reject(ActionRejectionReason.DUPLICATE_ACTION),
      NotificationActionGuard.validateAndConsume(token, NotificationActionKind.MARK_READ, 1L, false, false, decision1, rev)
    )
    assertEquals(
      ActionExecutionDecision.Allow(listOf(20L, 21L)),
      NotificationActionGuard.validateAndConsume(token, NotificationActionKind.MARK_READ, 2L, false, false, decision2, rev)
    )
    // Grant is removed once all threads are consumed.
    assertNull(NotificationActionGuard.peekGrant(token))
  }

  @Test
  fun carProjectionParserFailsClosedOnUnknownValues() {
    assertEquals(ProjectionState.DISCONNECTED, CarProjectionDetector.parseConnectionType(0))
    assertEquals(ProjectionState.CONNECTED, CarProjectionDetector.parseConnectionType(1))
    assertEquals(ProjectionState.CONNECTED, CarProjectionDetector.parseConnectionType(2))
    assertEquals(ProjectionState.INDETERMINATE, CarProjectionDetector.parseConnectionType(-1))
    assertEquals(ProjectionState.INDETERMINATE, CarProjectionDetector.parseConnectionType(99))
  }

  @Test
  fun assistantVoiceAliasesMatchAppNameOnlyNeverRecipients() {
    assertTrue(AssistantVoiceAliases.matchesAppName("Collie", AssistantVoiceAliases.SlotRole.APP_NAME))
    assertTrue(AssistantVoiceAliases.matchesAppName("  kali ", AssistantVoiceAliases.SlotRole.APP_NAME))
    assertTrue(AssistantVoiceAliases.matchesAppName("Cali", AssistantVoiceAliases.SlotRole.APP_NAME))
    assertTrue(AssistantVoiceAliases.matchesAppName("Callie", AssistantVoiceAliases.SlotRole.APP_NAME))
    assertFalse(AssistantVoiceAliases.matchesAppName("Callie", AssistantVoiceAliases.SlotRole.RECIPIENT_NAME))
    assertFalse(AssistantVoiceAliases.matchesAppName("Signal", AssistantVoiceAliases.SlotRole.APP_NAME))
    assertFalse(AssistantVoiceAliases.matchesAppName("", AssistantVoiceAliases.SlotRole.APP_NAME))
  }
}
