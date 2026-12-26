/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.notifications.connected

import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import org.thoughtcrime.securesms.keyvalue.AndroidAutoValues
import org.thoughtcrime.securesms.notifications.v2.ConversationId
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * In-memory registry of active notification action tokens for reply and mark-as-read actions.
 *
 * Tokens are bound to the full [ConversationId] (thread + optional groupStoryId), the exact
 * eligible message IDs offered when the notification was posted, the active account identity,
 * whether reactions/votes were part of the offer, and a monotonic expiry deadline.
 *
 * Because the registry is purely in-memory, process death, lock/wipe, revocation, account change,
 * replacement, or policy tightening automatically invalidates stale PendingIntents delivered later
 * by a watch or car head unit.
 */
object NotificationActionGuard {

  private const val MAX_TRACKED_TOKENS = 256
  internal val DEFAULT_GRANT_TTL_MS = TimeUnit.HOURS.toMillis(12)

  private data class GrantSlot(
    val kind: NotificationActionKind,
    val conversationId: ConversationId? // null = summary slot
  )

  data class ActionGrant(
    val token: String,
    val kind: NotificationActionKind,
    val conversationsToMessageIds: Map<ConversationId, List<Long>>,
    val policyRevision: Long,
    val accountIdentity: String,
    val clearReactionsAndVotes: Boolean,
    val createdElapsedRealtimeMs: Long,
    val expiresElapsedRealtimeMs: Long,
    val consumed: AtomicBoolean = AtomicBoolean(false),
    val consumedConversations: MutableSet<ConversationId> = ConcurrentHashMap.newKeySet()
  ) {
    fun isExpired(nowElapsedMs: Long): Boolean = nowElapsedMs > expiresElapsedRealtimeMs
  }

  private val grants = ConcurrentHashMap<String, ActionGrant>()
  private val activeSlotTokens = ConcurrentHashMap<GrantSlot, String>()
  private val accountRevoked = AtomicBoolean(false)

  @Volatile
  private var elapsedClock: () -> Long = {
    try {
      SystemClock.elapsedRealtime()
    } catch (_: Throwable) {
      System.nanoTime() / 1_000_000L
    }
  }

  @JvmStatic
  fun isAccountRevoked(): Boolean = accountRevoked.get()

  /**
   * Local revocation seam: stops publication and invalidates all outstanding action tokens
   * immediately. Wired into remote-recovery / account wipe hooks and tests.
   */
  @JvmStatic
  fun markAccountRevoked() {
    accountRevoked.set(true)
    grants.clear()
    activeSlotTokens.clear()
    AndroidAutoValues.bumpPolicyRevision()
  }

  /**
   * Invalidates all outstanding action tokens (e.g. when policy tightens, projection activates,
   * or the app locks).
   */
  @JvmStatic
  fun invalidateAll() {
    grants.clear()
    activeSlotTokens.clear()
  }

  @JvmStatic
  fun retireForConversation(conversationId: ConversationId) {
    for (kind in NotificationActionKind.entries) {
      retireForConversation(conversationId, kind)
    }
  }

  @JvmStatic
  fun retireForConversation(conversationId: ConversationId, kind: NotificationActionKind) {
    val slot = GrantSlot(kind, conversationId)
    val oldToken = activeSlotTokens.remove(slot)
    if (oldToken != null) {
      grants.remove(oldToken)?.consumed?.set(true)
    }
  }

  @JvmStatic
  fun retireSummary() {
    val slot = GrantSlot(NotificationActionKind.MARK_READ, null)
    val oldToken = activeSlotTokens.remove(slot)
    if (oldToken != null) {
      grants.remove(oldToken)?.consumed?.set(true)
    }
  }

  @JvmStatic
  fun hasLiveGrantFor(
    conversationId: ConversationId,
    nowElapsedMs: Long = elapsedClock()
  ): Boolean {
    val replyToken = activeSlotTokens[GrantSlot(NotificationActionKind.REPLY, conversationId)]
    val readToken = activeSlotTokens[GrantSlot(NotificationActionKind.MARK_READ, conversationId)]
    val replyLive = replyToken == null || isTokenLive(replyToken, nowElapsedMs)
    val readLive = readToken == null || isTokenLive(readToken, nowElapsedMs)
    return (replyToken != null || readToken != null) && replyLive && readLive
  }

  @JvmStatic
  fun issueSingleConversationGrant(
    kind: NotificationActionKind,
    conversationId: ConversationId,
    eligibleMessageIds: List<Long>,
    clearReactionsAndVotes: Boolean = false,
    policyRevision: Long = AndroidAutoValues.policyRevision,
    accountIdentity: String? = AndroidAutoValues.currentAccountIdentity(),
    nowElapsedMs: Long = elapsedClock()
  ): String? {
    if (accountRevoked.get() || eligibleMessageIds.isEmpty() || accountIdentity.isNullOrBlank()) {
      return null
    }
    return issueGrantInternal(
      slot = GrantSlot(kind, conversationId),
      kind = kind,
      conversationsToMessageIds = mapOf(conversationId to eligibleMessageIds.distinct()),
      clearReactionsAndVotes = clearReactionsAndVotes,
      policyRevision = policyRevision,
      accountIdentity = accountIdentity,
      nowElapsedMs = nowElapsedMs
    )
  }

  @JvmStatic
  fun issueSummaryGrant(
    kind: NotificationActionKind,
    conversationsToMessageIds: Map<ConversationId, List<Long>>,
    clearReactionsAndVotes: Boolean = false,
    policyRevision: Long = AndroidAutoValues.policyRevision,
    accountIdentity: String? = AndroidAutoValues.currentAccountIdentity(),
    nowElapsedMs: Long = elapsedClock()
  ): String? {
    if (accountRevoked.get() || accountIdentity.isNullOrBlank()) {
      return null
    }
    val nonEmpty = conversationsToMessageIds.filterValues { it.isNotEmpty() }
    if (nonEmpty.isEmpty()) {
      return null
    }
    return issueGrantInternal(
      slot = GrantSlot(kind, null),
      kind = kind,
      conversationsToMessageIds = nonEmpty,
      clearReactionsAndVotes = clearReactionsAndVotes,
      policyRevision = policyRevision,
      accountIdentity = accountIdentity,
      nowElapsedMs = nowElapsedMs
    )
  }

  private fun issueGrantInternal(
    slot: GrantSlot,
    kind: NotificationActionKind,
    conversationsToMessageIds: Map<ConversationId, List<Long>>,
    clearReactionsAndVotes: Boolean,
    policyRevision: Long,
    accountIdentity: String,
    nowElapsedMs: Long
  ): String {
    // Retire any previous grant for this exact notification slot so replaced posts cannot stay live.
    activeSlotTokens.remove(slot)?.let { oldToken ->
      grants.remove(oldToken)?.consumed?.set(true)
    }

    evictExpiredAndOldestIfNeeded(nowElapsedMs)
    val token = UUID.randomUUID().toString()
    grants[token] = ActionGrant(
      token = token,
      kind = kind,
      conversationsToMessageIds = conversationsToMessageIds,
      policyRevision = policyRevision,
      accountIdentity = accountIdentity,
      clearReactionsAndVotes = clearReactionsAndVotes,
      createdElapsedRealtimeMs = nowElapsedMs,
      expiresElapsedRealtimeMs = nowElapsedMs + DEFAULT_GRANT_TTL_MS
    )
    activeSlotTokens[slot] = token
    return token
  }

  /**
   * Non-consuming preflight check (e.g. before preparing an OutgoingMessage).
   * Always follow up with [validateAndConsume] right at the write boundary.
   */
  @JvmStatic
  @JvmOverloads
  fun validateWithoutConsuming(
    token: String?,
    kind: NotificationActionKind,
    conversationId: ConversationId,
    passphraseLocked: Boolean,
    screenLocked: Boolean,
    currentDecision: ConversationExposureDecision,
    currentPolicyRevision: Long = AndroidAutoValues.policyRevision,
    currentAccountIdentity: String? = AndroidAutoValues.currentAccountIdentity(),
    nowElapsedMs: Long = elapsedClock()
  ): ActionExecutionDecision {
    val grant = token?.let { grants[it] }
    val tokenKnown = grant != null && grant.kind == kind && grant.conversationsToMessageIds.containsKey(conversationId)
    val offeredIds = if (tokenKnown) grant!!.conversationsToMessageIds[conversationId].orEmpty() else emptyList()
    val alreadyConsumed = grant?.consumed?.get() == true || (grant != null && grant.consumedConversations.contains(conversationId))
    val accountMatches = grant != null && !currentAccountIdentity.isNullOrBlank() && grant.accountIdentity == currentAccountIdentity
    val tokenExpired = grant != null && grant.isExpired(nowElapsedMs)

    return ConnectedDeviceNotificationPolicy.evaluateActionExecution(
      kind = kind,
      passphraseLocked = passphraseLocked,
      screenLocked = screenLocked,
      accountRevoked = accountRevoked.get(),
      tokenKnown = tokenKnown,
      alreadyConsumed = alreadyConsumed,
      actionPolicyRevision = grant?.policyRevision ?: -1L,
      currentPolicyRevision = currentPolicyRevision,
      currentDecision = currentDecision,
      offeredMessageIds = offeredIds,
      accountIdentityMatches = if (tokenKnown) accountMatches else true,
      tokenExpired = tokenExpired
    )
  }

  @JvmStatic
  @JvmOverloads
  fun validateAndConsume(
    token: String?,
    kind: NotificationActionKind,
    conversationId: ConversationId,
    passphraseLocked: Boolean,
    screenLocked: Boolean,
    currentDecision: ConversationExposureDecision,
    currentPolicyRevision: Long = AndroidAutoValues.policyRevision,
    currentAccountIdentity: String? = AndroidAutoValues.currentAccountIdentity(),
    nowElapsedMs: Long = elapsedClock()
  ): ActionExecutionDecision {
    val grant = token?.let { grants[it] }
    val decision = validateWithoutConsuming(
      token = token,
      kind = kind,
      conversationId = conversationId,
      passphraseLocked = passphraseLocked,
      screenLocked = screenLocked,
      currentDecision = currentDecision,
      currentPolicyRevision = currentPolicyRevision,
      currentAccountIdentity = currentAccountIdentity,
      nowElapsedMs = nowElapsedMs
    )

    if (decision is ActionExecutionDecision.Allow && grant != null) {
      if (grant.conversationsToMessageIds.size <= 1) {
        if (!grant.consumed.compareAndSet(false, true)) {
          return ActionExecutionDecision.Reject(ActionRejectionReason.DUPLICATE_ACTION)
        }
        grants.remove(grant.token)
        activeSlotTokens.remove(GrantSlot(kind, conversationId), grant.token)
      } else {
        if (!grant.consumedConversations.add(conversationId)) {
          return ActionExecutionDecision.Reject(ActionRejectionReason.DUPLICATE_ACTION)
        }
        if (grant.consumedConversations.size >= grant.conversationsToMessageIds.size) {
          grant.consumed.set(true)
          grants.remove(grant.token)
          activeSlotTokens.remove(GrantSlot(kind, null), grant.token)
        }
      }
    }

    return decision
  }

  @JvmStatic
  fun consumeGrant(token: String?) {
    val grant = token?.let { grants.remove(it) } ?: return
    grant.consumed.set(true)
    activeSlotTokens.entries.removeIf { it.value == token }
  }

  @JvmStatic
  fun peekGrant(token: String?): ActionGrant? = token?.let { grants[it] }

  @VisibleForTesting
  @JvmStatic
  fun resetForTesting(clock: (() -> Long)? = null) {
    accountRevoked.set(false)
    grants.clear()
    activeSlotTokens.clear()
    elapsedClock = clock ?: {
      try {
        SystemClock.elapsedRealtime()
      } catch (_: Throwable) {
        System.nanoTime() / 1_000_000L
      }
    }
  }

  private fun isTokenLive(token: String, nowElapsedMs: Long): Boolean {
    val grant = grants[token] ?: return false
    return !grant.consumed.get() && !grant.isExpired(nowElapsedMs)
  }

  private fun evictExpiredAndOldestIfNeeded(nowElapsedMs: Long) {
    val expired = grants.values.filter { it.isExpired(nowElapsedMs) }.map { it.token }
    for (token in expired) {
      grants.remove(token)
      activeSlotTokens.entries.removeIf { it.value == token }
    }
    if (grants.size < MAX_TRACKED_TOKENS) return
    val oldest = grants.values.minByOrNull { it.createdElapsedRealtimeMs } ?: return
    grants.remove(oldest.token)
    activeSlotTokens.entries.removeIf { it.value == oldest.token }
  }
}
