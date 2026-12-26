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
import org.thoughtcrime.securesms.notifications.v2.ConversationId

class ConnectedDeviceNotificationPolicyTest {

  private val testAccount = "aci-test-account-1"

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
    isGroupStory: Boolean = false,
    chatDisappearingTimerSeconds: Int = 0
  ) = ConversationPolicyContext(
    threadId = threadId,
    isArchived = isArchived,
    isMessageRequestUnaccepted = isMessageRequestUnaccepted,
    isBlocked = isBlocked,
    isAnnouncementNonAdmin = isAnnouncementNonAdmin,
    isGroupStory = isGroupStory,
    chatDisappearingTimerSeconds = chatDisappearingTimerSeconds
  )

  private fun msg(
    id: Long,
    isDisappearingMessage: Boolean = false,
    hasDisappearingExpiry: Boolean = false,
    isViewOnce: Boolean = false,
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
        msg(5L, isEphemeralEvent = true),
        msg(6L, hasQuotedSensitiveContent = true),
        msg(7L)
      )
    )

    assertEquals(VisibleFields.NAME_AND_MESSAGE, decision.visibility)
    assertEquals(listOf(1L, 7L), decision.eligibleItemIds)
    assertEquals(setOf(2L, 3L, 5L, 6L), decision.excludedItemIds)
    assertTrue(decision.localOnly)
    // Excluded items exist in this thread while withholding is active, so both Mark as Read and
    // Reply are omitted to prevent linked-device read sync / sent-message transcript widening.
    assertFalse(decision.allowMarkAsRead)
    assertFalse(decision.allowReply)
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
    val conv42 = ConversationId.forConversation(42L)
    val replyToken = NotificationActionGuard.issueSingleConversationGrant(
      kind = NotificationActionKind.REPLY,
      conversationId = conv42,
      eligibleMessageIds = listOf(1L, 2L),
      policyRevision = rev,
      accountIdentity = testAccount
    )
    assertNotNull(replyToken)

    // First delivery succeeds and returns only the bounded offered subset (excluding newer message 3L).
    val first = NotificationActionGuard.validateAndConsume(
      token = replyToken,
      kind = NotificationActionKind.REPLY,
      conversationId = conv42,
      passphraseLocked = false,
      screenLocked = false,
      currentDecision = decision.copy(eligibleItemIds = listOf(1L, 2L, 3L)),
      currentPolicyRevision = rev,
      currentAccountIdentity = testAccount
    )
    assertEquals(ActionExecutionDecision.Allow(listOf(1L, 2L)), first)

    // Duplicate delivery of the same reply token is rejected.
    val duplicate = NotificationActionGuard.validateAndConsume(
      token = replyToken,
      kind = NotificationActionKind.REPLY,
      conversationId = conv42,
      passphraseLocked = false,
      screenLocked = false,
      currentDecision = decision,
      currentPolicyRevision = rev,
      currentAccountIdentity = testAccount
    )
    assertEquals(ActionExecutionDecision.Reject(ActionRejectionReason.TOKEN_UNKNOWN_OR_EXPIRED), duplicate)

    // Simulated revocation immediately invalidates outstanding grants and blocks new grants.
    val readToken = NotificationActionGuard.issueSingleConversationGrant(
      kind = NotificationActionKind.MARK_READ,
      conversationId = conv42,
      eligibleMessageIds = listOf(1L),
      policyRevision = rev,
      accountIdentity = testAccount
    )
    assertNotNull(readToken)

    NotificationActionGuard.markAccountRevoked()

    val afterRevoke = NotificationActionGuard.validateAndConsume(
      token = readToken,
      kind = NotificationActionKind.MARK_READ,
      conversationId = conv42,
      passphraseLocked = false,
      screenLocked = false,
      currentDecision = decision,
      currentPolicyRevision = AndroidAutoValues.policyRevision,
      currentAccountIdentity = testAccount
    )
    assertEquals(ActionExecutionDecision.Reject(ActionRejectionReason.ACCOUNT_REVOKED), afterRevoke)
    assertNull(
      NotificationActionGuard.issueSingleConversationGrant(
        kind = NotificationActionKind.REPLY,
        conversationId = conv42,
        eligibleMessageIds = listOf(1L),
        accountIdentity = testAccount
      )
    )
  }

  @Test
  fun multiThreadSummaryMarkReadAllowsEachOfferedThreadOnce() {
    val rev = AndroidAutoValues.policyRevision
    val conv1 = ConversationId.forConversation(1L)
    val conv2 = ConversationId.forConversation(2L)
    val token = NotificationActionGuard.issueSummaryGrant(
      kind = NotificationActionKind.MARK_READ,
      conversationsToMessageIds = mapOf(conv1 to listOf(10L), conv2 to listOf(20L, 21L)),
      policyRevision = rev,
      accountIdentity = testAccount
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
      NotificationActionGuard.validateAndConsume(token, NotificationActionKind.MARK_READ, conv1, false, false, decision1, rev, testAccount)
    )
    assertEquals(
      ActionExecutionDecision.Reject(ActionRejectionReason.DUPLICATE_ACTION),
      NotificationActionGuard.validateAndConsume(token, NotificationActionKind.MARK_READ, conv1, false, false, decision1, rev, testAccount)
    )
    assertEquals(
      ActionExecutionDecision.Allow(listOf(20L, 21L)),
      NotificationActionGuard.validateAndConsume(token, NotificationActionKind.MARK_READ, conv2, false, false, decision2, rev, testAccount)
    )
    // Grant is removed once all threads are consumed.
    assertNull(NotificationActionGuard.peekGrant(token))
  }

  @Test
  fun messageOnlyGlobalPrivacyIntersectsCleanlyWithConnectedModes() {
    val senderOnlyConnected = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = true,
      projectionState = ProjectionState.CONNECTED,
      passphraseLocked = false,
      screenLocked = false,
      globalPrivacy = GlobalNotificationPrivacy.MESSAGE_ONLY,
      settings = consentedFullSettings().copy(connectedMode = ConnectedDeviceExposureMode.SENDER_ONLY),
      accountRevoked = false,
      conversation = baseConversation(),
      items = listOf(msg(1L))
    )
    assertEquals(VisibleFields.NONE, senderOnlyConnected.visibility)

    val fullConnected = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = true,
      projectionState = ProjectionState.CONNECTED,
      passphraseLocked = false,
      screenLocked = false,
      globalPrivacy = GlobalNotificationPrivacy.MESSAGE_ONLY,
      settings = consentedFullSettings(),
      accountRevoked = false,
      conversation = baseConversation(),
      items = listOf(msg(1L))
    )
    assertEquals(VisibleFields.MESSAGE_ONLY, fullConnected.visibility)
    assertTrue(fullConnected.allowMarkAsRead)
  }

  @Test
  fun olderExcludedMessageOmitsMarkAsReadAndMarksSummaryLocalOnly() {
    val mixedThread = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = true,
      projectionState = ProjectionState.CONNECTED,
      passphraseLocked = false,
      screenLocked = false,
      globalPrivacy = GlobalNotificationPrivacy.ALL,
      settings = consentedFullSettings(),
      accountRevoked = false,
      conversation = baseConversation(threadId = 1L),
      items = listOf(msg(1L, isDisappearingMessage = true), msg(2L))
    )
    assertTrue(mixedThread.hasExcludedAtOrBeforeEligible)
    assertFalse(mixedThread.allowMarkAsRead)
    assertTrue(mixedThread.localOnly)

    val normalThread = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = true,
      projectionState = ProjectionState.CONNECTED,
      passphraseLocked = false,
      screenLocked = false,
      globalPrivacy = GlobalNotificationPrivacy.ALL,
      settings = consentedFullSettings(),
      accountRevoked = false,
      conversation = baseConversation(threadId = 2L),
      items = listOf(msg(3L))
    )
    val summary = ConnectedDeviceNotificationPolicy.evaluateSummary(true, listOf(mixedThread, normalThread))
    assertTrue(summary.localOnly)
    assertTrue(summary.hasAnyExcludedItems)
  }

  @Test
  fun groupStoryOmitsMarkAsRead() {
    val decision = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = true,
      projectionState = ProjectionState.CONNECTED,
      passphraseLocked = false,
      screenLocked = false,
      globalPrivacy = GlobalNotificationPrivacy.ALL,
      settings = consentedFullSettings(),
      accountRevoked = false,
      conversation = baseConversation(threadId = 7L, isGroupStory = true),
      items = listOf(msg(10L))
    )
    assertFalse(decision.allowMarkAsRead)
  }

  @Test
  fun actionGuardEnforcesAccountBindingSlotReplacementAndMonotonicExpiry() {
    var now = 10_000L
    NotificationActionGuard.resetForTesting { now }
    val conv = ConversationId.forConversation(9L)
    val rev = AndroidAutoValues.policyRevision
    val decision = ConnectedDeviceNotificationPolicy.evaluateConversation(
      flagEnabled = true,
      projectionState = ProjectionState.CONNECTED,
      passphraseLocked = false,
      screenLocked = false,
      globalPrivacy = GlobalNotificationPrivacy.ALL,
      settings = consentedFullSettings(),
      accountRevoked = false,
      conversation = baseConversation(threadId = 9L),
      items = listOf(msg(1L))
    )

    val firstToken = NotificationActionGuard.issueSingleConversationGrant(
      kind = NotificationActionKind.REPLY,
      conversationId = conv,
      eligibleMessageIds = listOf(1L),
      policyRevision = rev,
      accountIdentity = testAccount,
      nowElapsedMs = now
    )
    val secondToken = NotificationActionGuard.issueSingleConversationGrant(
      kind = NotificationActionKind.REPLY,
      conversationId = conv,
      eligibleMessageIds = listOf(1L),
      policyRevision = rev,
      accountIdentity = testAccount,
      nowElapsedMs = now
    )
    assertNotNull(firstToken)
    assertNotNull(secondToken)

    // Replaced slot grant is retired immediately.
    assertEquals(
      ActionExecutionDecision.Reject(ActionRejectionReason.TOKEN_UNKNOWN_OR_EXPIRED),
      NotificationActionGuard.validateWithoutConsuming(firstToken, NotificationActionKind.REPLY, conv, false, false, decision, rev, testAccount, now)
    )

    // Different account identity is rejected.
    assertEquals(
      ActionExecutionDecision.Reject(ActionRejectionReason.ACCOUNT_REVOKED),
      NotificationActionGuard.validateWithoutConsuming(secondToken, NotificationActionKind.REPLY, conv, false, false, decision, rev, "aci-different", now)
    )

    // Advancing monotonic clock past TTL expires the grant.
    now += NotificationActionGuard.DEFAULT_GRANT_TTL_MS + 1L
    assertFalse(NotificationActionGuard.hasLiveGrantFor(conv, now))
    assertEquals(
      ActionExecutionDecision.Reject(ActionRejectionReason.TOKEN_UNKNOWN_OR_EXPIRED),
      NotificationActionGuard.validateAndConsume(secondToken, NotificationActionKind.REPLY, conv, false, false, decision, rev, testAccount, now)
    )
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
