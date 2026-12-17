/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.collie.criteria

/**
 * The stage that decided a match. [wire] is the `decision` string of the shared
 * cross-platform reasons oracle (`criteria-parity-reasons-v1.json`). Display text is
 * produced separately by [CriteriaSummaryFormatter].
 */
enum class CriteriaReasonCode(val wire: String, val matched: Boolean) {
  /** The id is in `alwaysExcludeIds`. */
  ALWAYS_EXCLUDED("exclude_id", false),

  /** The id is in `alwaysIncludeIds`. */
  ALWAYS_INCLUDED("include_id", true),

  /** A condition in `except` matched; see [CriteriaEvaluationResult.exceptIndex]. */
  MATCHED_EXCEPT("except", false),

  /** Every condition of a group matched; see [CriteriaEvaluationResult.groupId]. */
  MATCHED_GROUP("group", true),

  /** No group matched, including when there are no groups. */
  NO_MATCH_GROUP("no_group", false)
}

/** Why one condition did or did not hold. Only [MATCHED] counts as true. */
enum class ClauseOutcome {
  MATCHED,
  NOT_MATCHED,

  /** The item has no value for the field (or a zero member count); fails for every operator. */
  VALUE_ABSENT,
  UNKNOWN_FIELD,
  FIELD_NOT_IN_DOMAIN,
  UNSUPPORTED_OPERATOR,
  INVALID_VALUE,

  /** A `chat.inFolder` lookup reached a folder already being evaluated. */
  FOLDER_CYCLE,
  UNKNOWN_FOLDER
}

data class ClauseEvaluation(
  val index: Int,
  val field: String,
  val op: String,
  val outcome: ClauseOutcome
) {
  val matched: Boolean get() = outcome == ClauseOutcome.MATCHED
}

data class GroupEvaluation(
  val index: Int,
  val groupId: String,
  val clauses: List<ClauseEvaluation>
) {
  /** Vacuous AND: a group without conditions matches. */
  val matched: Boolean get() = clauses.all { it.matched }
}

/**
 * The full explanation for one item.
 *
 * [groups] holds every condition of every group, in source order, when the decision is
 * [CriteriaReasonCode.MATCHED_GROUP] or [CriteriaReasonCode.NO_MATCH_GROUP]; for earlier
 * stages it is empty unless the caller asked for full diagnostics. [exceptClauses] holds
 * every `except` condition whenever the except stage ran.
 */
data class CriteriaEvaluationResult(
  val itemId: String,
  val reason: CriteriaReasonCode,
  val exceptIndex: Int? = null,
  val groupId: String? = null,
  val groupIndex: Int? = null,
  val groups: List<GroupEvaluation> = emptyList(),
  val exceptClauses: List<ClauseEvaluation> = emptyList(),
  internal val cycleDetected: Boolean = false
) {
  val matched: Boolean get() = reason.matched

  /** The language-neutral projection compared against the shared oracle. */
  fun toOracle(): OracleExplanation = OracleExplanation(
    decision = reason.wire,
    exceptIndex = exceptIndex,
    groupId = groupId,
    conditionResults = if (reason == CriteriaReasonCode.MATCHED_GROUP || reason == CriteriaReasonCode.NO_MATCH_GROUP) {
      groups.map { group -> group.clauses.map { it.matched } }
    } else {
      null
    }
  )
}

data class OracleExplanation(
  val decision: String,
  val exceptIndex: Int? = null,
  val groupId: String? = null,
  val conditionResults: List<List<Boolean>>? = null
)

/** Post-filters kept from Signal chat folders. They apply after the rule, so they also hide always-included chats. */
data class ChatFolderVisibility(
  val showOnlyUnread: Boolean = false,
  val showMutedChats: Boolean = true
) {
  fun hiddenReason(item: ChatCriteriaItem): VisibilityReasonCode? = when {
    showOnlyUnread && item.isUnread != true -> VisibilityReasonCode.HIDDEN_READ_IN_UNREAD_ONLY
    !showMutedChats && item.isMuted -> VisibilityReasonCode.HIDDEN_MUTED
    else -> null
  }

  companion object {
    val SHOW_ALL = ChatFolderVisibility()
  }
}

enum class VisibilityReasonCode {
  HIDDEN_READ_IN_UNREAD_ONLY,
  HIDDEN_MUTED
}

/** A folder as seen by `chat.inFolder`. */
data class ResolvedFolder(
  val spec: CollieCriteriaSpec,
  val visibility: ChatFolderVisibility = ChatFolderVisibility.SHOW_ALL
)

/** Looks up other folders for `chat.inFolder`. Returns null for an unknown or deleted folder. */
fun interface FolderResolver {
  fun resolve(folderId: String): ResolvedFolder?

  companion object {
    val NONE = FolderResolver { null }
  }
}
