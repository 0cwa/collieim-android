/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.notifications.connected

/**
 * Device-local visibility choice while Android Auto projection is connected (or indeterminate).
 * Default is [HIDE_DETAILS] so connected devices never receive names or message text unasked.
 */
enum class ConnectedDeviceExposureMode(val storageKey: String) {
  HIDE_DETAILS("hide_details"),
  SENDER_ONLY("sender_only"),
  NAME_AND_MESSAGE("name_and_message");

  companion object {
    @JvmStatic
    fun fromStorageKey(key: String?): ConnectedDeviceExposureMode {
      return entries.firstOrNull { it.storageKey == key } ?: HIDE_DETAILS
    }
  }
}

/**
 * Projection state returned by the Android Auto host connection provider.
 *
 * - [DISCONNECTED]: Host is present and explicitly reports no active projection.
 * - [CONNECTED]: Host is present and reports active projection.
 * - [UNAVAILABLE]: Host is absent (e.g. pure FOSS device without Android Auto); ordinary
 *   notifications are left alone.
 * - [INDETERMINATE]: Host is present (or could not be ruled out) but the query failed, returned
 *   an unexpected value, or failed provider verification. Fail closed: apply connected restrictions.
 */
enum class ProjectionState {
  DISCONNECTED,
  CONNECTED,
  UNAVAILABLE,
  INDETERMINATE;

  val requiresConnectedRestriction: Boolean
    get() = this == CONNECTED || this == INDETERMINATE
}

/**
 * Mirrors global Notification Privacy preference without depending on Android classes so the
 * policy evaluator stays pure and JVM-testable.
 */
enum class GlobalNotificationPrivacy {
  ALL,
  CONTACT_ONLY,
  NOTHING
}

enum class VisibleFields {
  NONE,
  SENDER_ONLY,
  NAME_AND_MESSAGE;

  fun minOf(other: VisibleFields): VisibleFields {
    return if (this.ordinal <= other.ordinal) this else other
  }
}

data class ConnectedDevicePolicySettings(
  val connectedMode: ConnectedDeviceExposureMode = ConnectedDeviceExposureMode.HIDE_DETAILS,
  val allowVoiceReplies: Boolean = true,
  val alwaysWithholdExcluded: Boolean = false,
  val suppressWatchBridgingForExcluded: Boolean = true,
  val excludeDisappearing: Boolean = true,
  val excludeViewOnce: Boolean = true,
  val excludeArchived: Boolean = true,
  val excludeMessageRequests: Boolean = true,
  val excludeVoiceTranscripts: Boolean = true,
  val accountDisclosureConsent: Boolean = false
)

data class ConversationPolicyContext(
  val threadId: Long,
  val isArchived: Boolean = false,
  val isMessageRequestUnaccepted: Boolean = false,
  val isBlocked: Boolean = false,
  val isMuted: Boolean = false,
  val isGroup: Boolean = false,
  val isPushV1Group: Boolean = false,
  val isAnnouncementNonAdmin: Boolean = false,
  val chatDisappearingTimerSeconds: Int = 0
)

data class MessagePolicyContext(
  val id: Long,
  val timestamp: Long,
  val isReaction: Boolean = false,
  val isDisappearingMessage: Boolean = false,
  val hasDisappearingExpiry: Boolean = false,
  val isViewOnce: Boolean = false,
  val hasVoiceTranscript: Boolean = false,
  val isEphemeralEvent: Boolean = false,
  val hasQuotedSensitiveContent: Boolean = false,
  val canReply: Boolean = true
)

data class ConversationExposureDecision(
  val threadId: Long,
  val visibility: VisibleFields,
  val localOnly: Boolean,
  val allowMarkAsRead: Boolean,
  val allowReply: Boolean,
  val eligibleItemIds: List<Long>,
  val excludedItemIds: Set<Long>,
  val suppressCompletely: Boolean,
  val policyApplied: Boolean
) {
  val hasExclusions: Boolean
    get() = excludedItemIds.isNotEmpty()
}

data class SummaryExposureDecision(
  val visibility: VisibleFields,
  val localOnly: Boolean,
  val allowMarkAllAsRead: Boolean,
  val eligibleThreadIds: List<Long>,
  val excludedThreadIds: Set<Long>,
  val eligibleMessageCount: Int,
  val suppressCompletely: Boolean,
  val policyApplied: Boolean
)

enum class NotificationActionKind {
  REPLY,
  MARK_READ
}

enum class ActionRejectionReason {
  ACCOUNT_REVOKED,
  PASSPHRASE_LOCKED,
  SCREEN_LOCKED,
  POLICY_CHANGED,
  TOKEN_UNKNOWN_OR_EXPIRED,
  DUPLICATE_ACTION,
  CONSENT_MISSING,
  ACTION_NOT_ALLOWED,
  NO_ELIGIBLE_MESSAGES
}

sealed interface ActionExecutionDecision {
  data class Allow(val allowedMessageIds: List<Long>) : ActionExecutionDecision
  data class Reject(val reason: ActionRejectionReason) : ActionExecutionDecision
}

/**
 * Pure, deterministic evaluator for connected-device notification exposure, summary aggregation,
 * and action re-validation.
 */
object ConnectedDeviceNotificationPolicy {

  fun evaluateConversation(
    flagEnabled: Boolean,
    projectionState: ProjectionState,
    passphraseLocked: Boolean,
    screenLocked: Boolean,
    globalPrivacy: GlobalNotificationPrivacy,
    settings: ConnectedDevicePolicySettings,
    accountRevoked: Boolean,
    conversation: ConversationPolicyContext,
    items: List<MessagePolicyContext>
  ): ConversationExposureDecision {
    if (!flagEnabled) {
      val globalVis = globalPrivacy.toVisibleFields()
      val unlocked = !passphraseLocked
      val canAct = unlocked && globalVis == VisibleFields.NAME_AND_MESSAGE &&
        !conversation.isPushV1Group &&
        !conversation.isMessageRequestUnaccepted &&
        !conversation.isBlocked
      val canReply = canAct && !conversation.isAnnouncementNonAdmin && items.lastOrNull()?.canReply == true
      return ConversationExposureDecision(
        threadId = conversation.threadId,
        visibility = globalVis,
        localOnly = false,
        allowMarkAsRead = canAct,
        allowReply = canReply,
        eligibleItemIds = items.map { it.id },
        excludedItemIds = emptySet(),
        suppressCompletely = false,
        policyApplied = false
      )
    }

    if (accountRevoked) {
      return ConversationExposureDecision(
        threadId = conversation.threadId,
        visibility = VisibleFields.NONE,
        localOnly = true,
        allowMarkAsRead = false,
        allowReply = false,
        eligibleItemIds = emptyList(),
        excludedItemIds = items.map { it.id }.toSet(),
        suppressCompletely = true,
        policyApplied = true
      )
    }

    val excludedIds = computeExcludedItemIds(settings, conversation, items)
    val eligibleItems = items.filterNot { it.id in excludedIds }
    val hasAnyExcluded = excludedIds.isNotEmpty()
    val allExcluded = items.isNotEmpty() && eligibleItems.isEmpty()

    val connectedRestrictionActive = projectionState.requiresConnectedRestriction
    val withholdExcludedNow = connectedRestrictionActive || settings.alwaysWithholdExcluded
    val localOnly = hasAnyExcluded && settings.suppressWatchBridgingForExcluded

    val globalCap = globalPrivacy.toVisibleFields()

    // Base visibility from global privacy and connected mode.
    var visibility = globalCap
    if (connectedRestrictionActive) {
      val modeCap = when {
        !settings.accountDisclosureConsent -> VisibleFields.NONE
        settings.connectedMode == ConnectedDeviceExposureMode.HIDE_DETAILS -> VisibleFields.NONE
        settings.connectedMode == ConnectedDeviceExposureMode.SENDER_ONLY -> VisibleFields.SENDER_ONLY
        else -> VisibleFields.NAME_AND_MESSAGE
      }
      visibility = visibility.minOf(modeCap)
    }

    // Locks always tighten exposure: passphrase lock hides details and actions;
    // biometric screen lock prevents message preview/actions while connected.
    if (passphraseLocked) {
      visibility = visibility.minOf(if (connectedRestrictionActive) VisibleFields.NONE else globalCap)
    } else if (screenLocked && connectedRestrictionActive) {
      visibility = visibility.minOf(VisibleFields.NONE)
    }

    // If all items are excluded and withholding is active, drop to generic NONE.
    if (allExcluded && withholdExcludedNow) {
      visibility = VisibleFields.NONE
    }

    val exposedItems = if (withholdExcludedNow) eligibleItems else items
    val canMutate = !passphraseLocked &&
      !screenLocked &&
      visibility == VisibleFields.NAME_AND_MESSAGE &&
      !conversation.isBlocked &&
      !conversation.isMessageRequestUnaccepted &&
      !conversation.isPushV1Group &&
      exposedItems.isNotEmpty()

    val allowMarkAsRead = canMutate
    val allowReply = canMutate &&
      !conversation.isAnnouncementNonAdmin &&
      exposedItems.lastOrNull()?.canReply == true &&
      (!connectedRestrictionActive || settings.allowVoiceReplies)

    val policyApplied = connectedRestrictionActive ||
      (withholdExcludedNow && hasAnyExcluded) ||
      localOnly

    return ConversationExposureDecision(
      threadId = conversation.threadId,
      visibility = visibility,
      localOnly = localOnly,
      allowMarkAsRead = allowMarkAsRead,
      allowReply = allowReply,
      eligibleItemIds = if (allowMarkAsRead || visibility == VisibleFields.NAME_AND_MESSAGE) exposedItems.map { it.id } else emptyList(),
      excludedItemIds = excludedIds,
      suppressCompletely = false,
      policyApplied = policyApplied
    )
  }

  fun evaluateSummary(
    flagEnabled: Boolean,
    decisions: List<ConversationExposureDecision>
  ): SummaryExposureDecision {
    if (decisions.isEmpty()) {
      return SummaryExposureDecision(
        visibility = VisibleFields.NONE,
        localOnly = false,
        allowMarkAllAsRead = false,
        eligibleThreadIds = emptyList(),
        excludedThreadIds = emptySet(),
        eligibleMessageCount = 0,
        suppressCompletely = true,
        policyApplied = flagEnabled
      )
    }

    if (decisions.all { it.suppressCompletely }) {
      return SummaryExposureDecision(
        visibility = VisibleFields.NONE,
        localOnly = true,
        allowMarkAllAsRead = false,
        eligibleThreadIds = emptyList(),
        excludedThreadIds = decisions.map { it.threadId }.toSet(),
        eligibleMessageCount = 0,
        suppressCompletely = true,
        policyApplied = flagEnabled
      )
    }

    val active = decisions.filterNot { it.suppressCompletely }
    val minVisibility = active.fold(VisibleFields.NAME_AND_MESSAGE) { acc, d -> acc.minOf(d.visibility) }
    val allLocalOnly = active.all { it.localOnly }
    val eligibleForRead = active.filter { it.allowMarkAsRead && it.eligibleItemIds.isNotEmpty() }
    val excludedThreads = active.filterNot { it.allowMarkAsRead && it.eligibleItemIds.isNotEmpty() }.map { it.threadId }.toSet()

    // Never allow summary "Mark all as read" to touch an excluded thread; only offer it when
    // at least one thread is eligible and we can pass the bounded eligible thread list.
    val allowMarkAllAsRead = eligibleForRead.isNotEmpty() && minVisibility == VisibleFields.NAME_AND_MESSAGE
    val eligibleMessageCount = if (minVisibility == VisibleFields.NONE) {
      active.size
    } else {
      active.sumOf { it.eligibleItemIds.size.coerceAtLeast(if (it.visibility != VisibleFields.NONE) 1 else 0) }
    }

    return SummaryExposureDecision(
      visibility = minVisibility,
      localOnly = allLocalOnly,
      allowMarkAllAsRead = allowMarkAllAsRead,
      eligibleThreadIds = eligibleForRead.map { it.threadId },
      excludedThreadIds = excludedThreads,
      eligibleMessageCount = eligibleMessageCount,
      suppressCompletely = false,
      policyApplied = flagEnabled && active.any { it.policyApplied }
    )
  }

  fun evaluateActionExecution(
    kind: NotificationActionKind,
    passphraseLocked: Boolean,
    screenLocked: Boolean,
    accountRevoked: Boolean,
    tokenKnown: Boolean,
    alreadyConsumed: Boolean,
    actionPolicyRevision: Long,
    currentPolicyRevision: Long,
    currentDecision: ConversationExposureDecision,
    offeredMessageIds: List<Long>
  ): ActionExecutionDecision {
    if (accountRevoked) {
      return ActionExecutionDecision.Reject(ActionRejectionReason.ACCOUNT_REVOKED)
    }
    if (passphraseLocked) {
      return ActionExecutionDecision.Reject(ActionRejectionReason.PASSPHRASE_LOCKED)
    }
    if (screenLocked) {
      return ActionExecutionDecision.Reject(ActionRejectionReason.SCREEN_LOCKED)
    }
    if (!tokenKnown) {
      return ActionExecutionDecision.Reject(ActionRejectionReason.TOKEN_UNKNOWN_OR_EXPIRED)
    }
    if (alreadyConsumed) {
      return ActionExecutionDecision.Reject(ActionRejectionReason.DUPLICATE_ACTION)
    }
    if (actionPolicyRevision != currentPolicyRevision) {
      return ActionExecutionDecision.Reject(ActionRejectionReason.POLICY_CHANGED)
    }

    val allowed = when (kind) {
      NotificationActionKind.REPLY -> currentDecision.allowReply
      NotificationActionKind.MARK_READ -> currentDecision.allowMarkAsRead
    }
    if (!allowed) {
      return ActionExecutionDecision.Reject(ActionRejectionReason.ACTION_NOT_ALLOWED)
    }

    // Intersect the originally offered message IDs with currently eligible IDs so newly excluded
    // messages or later arrivals are never marked read by a stale action.
    val currentlyEligible = currentDecision.eligibleItemIds.toSet()
    val bounded = offeredMessageIds.filter { it in currentlyEligible }
    if (bounded.isEmpty()) {
      return ActionExecutionDecision.Reject(ActionRejectionReason.NO_ELIGIBLE_MESSAGES)
    }

    return ActionExecutionDecision.Allow(bounded)
  }

  private fun computeExcludedItemIds(
    settings: ConnectedDevicePolicySettings,
    conversation: ConversationPolicyContext,
    items: List<MessagePolicyContext>
  ): Set<Long> {
    if (items.isEmpty()) return emptySet()

    val conversationExcluded = (settings.excludeArchived && conversation.isArchived) ||
      (settings.excludeMessageRequests && conversation.isMessageRequestUnaccepted) ||
      (settings.excludeDisappearing && conversation.chatDisappearingTimerSeconds > 0) ||
      conversation.isBlocked

    if (conversationExcluded) {
      return items.map { it.id }.toSet()
    }

    val excluded = mutableSetOf<Long>()
    for (item in items) {
      val isExcluded = (settings.excludeDisappearing && (item.isDisappearingMessage || item.hasDisappearingExpiry)) ||
        (settings.excludeViewOnce && item.isViewOnce) ||
        (settings.excludeVoiceTranscripts && item.hasVoiceTranscript) ||
        item.isEphemeralEvent ||
        ((settings.excludeDisappearing || settings.excludeViewOnce) && item.hasQuotedSensitiveContent)
      if (isExcluded) {
        excluded += item.id
      }
    }
    return excluded
  }

  private fun GlobalNotificationPrivacy.toVisibleFields(): VisibleFields {
    return when (this) {
      GlobalNotificationPrivacy.ALL -> VisibleFields.NAME_AND_MESSAGE
      GlobalNotificationPrivacy.CONTACT_ONLY -> VisibleFields.SENDER_ONLY
      GlobalNotificationPrivacy.NOTHING -> VisibleFields.NONE
    }
  }
}
