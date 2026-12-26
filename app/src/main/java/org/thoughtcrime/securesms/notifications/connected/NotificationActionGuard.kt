/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.notifications.connected

import androidx.annotation.VisibleForTesting
import org.thoughtcrime.securesms.keyvalue.AndroidAutoValues
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * In-memory registry of active notification action tokens for reply and mark-as-read actions.
 *
 * Tokens are bound to the thread, the exact eligible message IDs offered when the notification
 * was posted, and the policy revision at post time. Because the registry is purely in-memory,
 * process death, lock/wipe, revocation, or policy tightening automatically invalidates stale
 * PendingIntents delivered later by a watch or car head unit.
 */
object NotificationActionGuard {

  private const val MAX_TRACKED_TOKENS = 256

  data class ActionGrant(
    val token: String,
    val kind: NotificationActionKind,
    val threadIdsToMessageIds: Map<Long, List<Long>>,
    val policyRevision: Long,
    val createdAtMs: Long,
    val consumed: AtomicBoolean = AtomicBoolean(false),
    val consumedThreads: MutableSet<Long> = ConcurrentHashMap.newKeySet()
  )

  private val grants = ConcurrentHashMap<String, ActionGrant>()
  private val accountRevoked = AtomicBoolean(false)

  @JvmStatic
  fun isAccountRevoked(): Boolean = accountRevoked.get()

  /**
   * Local revocation seam: stops publication and invalidates all outstanding action tokens
   * immediately. Used by tests and future account-lifecycle hooks.
   */
  @JvmStatic
  fun markAccountRevoked() {
    accountRevoked.set(true)
    grants.clear()
    AndroidAutoValues.bumpPolicyRevision()
  }

  /**
   * Invalidates all outstanding action tokens (e.g. when policy tightens or the app locks).
   */
  @JvmStatic
  fun invalidateAll() {
    grants.clear()
  }

  @JvmStatic
  fun issueSingleThreadGrant(
    kind: NotificationActionKind,
    threadId: Long,
    eligibleMessageIds: List<Long>,
    policyRevision: Long = AndroidAutoValues.policyRevision,
    nowMs: Long = System.currentTimeMillis()
  ): String? {
    if (accountRevoked.get() || eligibleMessageIds.isEmpty()) {
      return null
    }
    return issueMultiThreadGrant(
      kind = kind,
      threadIdsToMessageIds = mapOf(threadId to eligibleMessageIds.distinct()),
      policyRevision = policyRevision,
      nowMs = nowMs
    )
  }

  @JvmStatic
  fun issueMultiThreadGrant(
    kind: NotificationActionKind,
    threadIdsToMessageIds: Map<Long, List<Long>>,
    policyRevision: Long = AndroidAutoValues.policyRevision,
    nowMs: Long = System.currentTimeMillis()
  ): String? {
    if (accountRevoked.get()) {
      return null
    }
    val nonEmpty = threadIdsToMessageIds.filterValues { it.isNotEmpty() }
    if (nonEmpty.isEmpty()) {
      return null
    }

    evictOldestIfNeeded()
    val token = UUID.randomUUID().toString()
    grants[token] = ActionGrant(
      token = token,
      kind = kind,
      threadIdsToMessageIds = nonEmpty,
      policyRevision = policyRevision,
      createdAtMs = nowMs
    )
    return token
  }

  @JvmStatic
  fun validateAndConsume(
    token: String?,
    kind: NotificationActionKind,
    threadId: Long,
    passphraseLocked: Boolean,
    screenLocked: Boolean,
    currentDecision: ConversationExposureDecision,
    currentPolicyRevision: Long = AndroidAutoValues.policyRevision
  ): ActionExecutionDecision {
    val grant = token?.let { grants[it] }
    val tokenKnown = grant != null && grant.kind == kind && grant.threadIdsToMessageIds.containsKey(threadId)
    val offeredIds = if (tokenKnown) grant!!.threadIdsToMessageIds[threadId].orEmpty() else emptyList()
    val alreadyConsumed = grant?.consumed?.get() == true

    val decision = ConnectedDeviceNotificationPolicy.evaluateActionExecution(
      kind = kind,
      passphraseLocked = passphraseLocked,
      screenLocked = screenLocked,
      accountRevoked = accountRevoked.get(),
      tokenKnown = tokenKnown,
      alreadyConsumed = alreadyConsumed,
      actionPolicyRevision = grant?.policyRevision ?: -1L,
      currentPolicyRevision = currentPolicyRevision,
      currentDecision = currentDecision,
      offeredMessageIds = offeredIds
    )

    if (decision is ActionExecutionDecision.Allow && grant != null) {
      if (grant.threadIdsToMessageIds.size <= 1) {
        if (!grant.consumed.compareAndSet(false, true)) {
          return ActionExecutionDecision.Reject(ActionRejectionReason.DUPLICATE_ACTION)
        }
        grants.remove(grant.token)
      } else {
        if (!grant.consumedThreads.add(threadId)) {
          return ActionExecutionDecision.Reject(ActionRejectionReason.DUPLICATE_ACTION)
        }
        if (grant.consumedThreads.size >= grant.threadIdsToMessageIds.size) {
          grant.consumed.set(true)
          grants.remove(grant.token)
        }
      }
    }

    return decision
  }

  @JvmStatic
  fun consumeGrant(token: String?) {
    val grant = token?.let { grants.remove(it) } ?: return
    grant.consumed.set(true)
  }

  @JvmStatic
  fun peekGrant(token: String?): ActionGrant? = token?.let { grants[it] }

  @VisibleForTesting
  @JvmStatic
  fun resetForTesting() {
    accountRevoked.set(false)
    grants.clear()
  }

  private fun evictOldestIfNeeded() {
    if (grants.size < MAX_TRACKED_TOKENS) return
    val oldest = grants.values.minByOrNull { it.createdAtMs } ?: return
    grants.remove(oldest.token)
  }
}
