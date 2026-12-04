/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.collie.criteria

/** Inclusive bounds on active full members including self; a null bound is open. */
data class GroupSizeRule(val minMembers: Int? = null, val maxMembers: Int? = null) {
  val isBounded: Boolean get() = minMembers != null || maxMembers != null
}

/**
 * The Smart Chat Tabs folder settings, with chat ids as strings. The Signal-synced fields keep
 * their meaning; [groupSizeRule] lives in Collie's local overlay store.
 *
 * Canonical form (Smart Chat Tabs spec 2.1): a bounded [groupSizeRule] keeps
 * [includeAllGroupChats] true so stock Signal clients show groups rather than an empty folder.
 */
data class SmartChatFolderConfig(
  val includeAllIndividualChats: Boolean = false,
  val includeAllGroupChats: Boolean = false,
  val groupSizeRule: GroupSizeRule? = null,
  val includedChats: List<String> = emptyList(),
  val excludedChats: List<String> = emptyList(),
  val showOnlyUnread: Boolean = false,
  val showMutedChats: Boolean = true
)

/**
 * A folder rule: the generic criteria plus the Signal visibility filters applied after it.
 * [originalConfig] preserves legacy fields in memory; it is not part of criteria JSON.
 * Persist the original folder configuration alongside the generic spec when those fields
 * must survive serialization.
 */
data class ChatFolderCriteria(
  val spec: CollieCriteriaSpec,
  val visibility: ChatFolderVisibility = ChatFolderVisibility.SHOW_ALL,
  /** Preserve legacy fields that do not affect the compiled predicate. */
  val originalConfig: SmartChatFolderConfig? = null
) {
  fun asResolvedFolder(): ResolvedFolder = ResolvedFolder(spec, visibility)
}

data class ChatFolderEvaluation(
  val criteria: CriteriaEvaluationResult,
  /** Set when the rule matched but a visibility filter hid the chat. */
  val hiddenBy: VisibilityReasonCode?
) {
  val visible: Boolean get() = criteria.matched && hiddenBy == null
}

/** Compiles Smart Chat Tabs folders to and from [CollieCriteriaSpec]. */
object ChatFolderCriteriaAdapter {
  const val DIRECT_GROUP_ID = "direct-chats"
  const val GROUP_GROUP_ID = "group-chats"

  private val DIRECT_TYPES = listOf(ChatType.DIRECT, ChatType.NOTE_TO_SELF)

  fun fromChatFolderConfig(config: SmartChatFolderConfig): ChatFolderCriteria {
    val groups = buildList {
      if (config.includeAllIndividualChats) {
        add(MatchGroup(DIRECT_GROUP_ID, listOf(CriteriaCondition(CriteriaField.CHAT_TYPE, CriteriaOperator.IS_ANY_OF, CriteriaValue.TextList(DIRECT_TYPES)))))
      }
      val sizeRule = config.groupSizeRule?.takeIf { it.isBounded }
      if (sizeRule != null || config.includeAllGroupChats) {
        add(MatchGroup(GROUP_GROUP_ID, listOfNotNull(CriteriaCondition(CriteriaField.CHAT_TYPE, CriteriaOperator.IS, CriteriaValue.Text(ChatType.GROUP)), sizeRule?.toCondition())))
      }
    }

    return ChatFolderCriteria(
      spec = CollieCriteriaSpec(
        domain = CriteriaDomain.CHAT,
        matchGroups = groups,
        alwaysIncludeIds = config.includedChats,
        alwaysExcludeIds = config.excludedChats,
        sort = SortSpec.defaultFor(CriteriaDomain.CHAT)
      ),
      visibility = ChatFolderVisibility(showOnlyUnread = config.showOnlyUnread, showMutedChats = config.showMutedChats),
      originalConfig = config
    )
  }

  /**
   * The Smart Chat Tabs settings for [criteria], or null when the rule uses anything those
   * settings cannot express (exceptions, other fields or extra groups). Sort is not part of
   * the folder settings and is ignored.
   */
  fun toChatFolderConfig(criteria: ChatFolderCriteria): SmartChatFolderConfig? {
    val spec = criteria.spec
    if (spec.domain != CriteriaDomain.CHAT || spec.except.isNotEmpty()) return null
    var direct = false
    var groups = false
    var sizeRule: GroupSizeRule? = null
    for (group in spec.matchGroups) {
      when {
        !direct && group.isDirectGroup() -> direct = true
        !groups && group.isGroupChatsGroup() -> {
          groups = true
          sizeRule = group.conditions.getOrNull(1)?.toGroupSizeRule()
        }

        else -> return null
      }
    }

    val result = SmartChatFolderConfig(
      includeAllIndividualChats = direct,
      includeAllGroupChats = groups,
      groupSizeRule = sizeRule,
      includedChats = spec.alwaysIncludeIds,
      excludedChats = spec.alwaysExcludeIds,
      showOnlyUnread = criteria.visibility.showOnlyUnread,
      showMutedChats = criteria.visibility.showMutedChats
    )
    val original = criteria.originalConfig ?: return result
    val oldGroup = fromChatFolderConfig(original).spec.matchGroups.firstOrNull { it.isGroupChatsGroup() }
    val newGroup = spec.matchGroups.firstOrNull { it.isGroupChatsGroup() }
    return if (oldGroup?.conditions == newGroup?.conditions) {
      result.copy(includeAllGroupChats = original.includeAllGroupChats, groupSizeRule = original.groupSizeRule)
    } else result
  }

  /** The folder rule, then the visibility filters; explicit includes still obey the filters. */
  fun evaluateChatFolderWithVisibility(
    criteria: ChatFolderCriteria,
    item: ChatCriteriaItem,
    folders: FolderResolver = FolderResolver.NONE,
    folderId: String? = null,
    fullDiagnostics: Boolean = false
  ): ChatFolderEvaluation {
    val result = CollieCriteriaEngine.evaluate(criteria.spec, item, folders, folderId, fullDiagnostics)
    return ChatFolderEvaluation(result, if (result.matched) criteria.visibility.hiddenReason(item) else null)
  }

  private fun GroupSizeRule.toCondition(): CriteriaCondition {
    val min = minMembers
    val max = maxMembers
    return when {
      min != null && max != null -> CriteriaCondition(CriteriaField.CHAT_GROUP_MEMBER_COUNT, CriteriaOperator.BETWEEN, CriteriaValue.Range(min.toDouble(), max.toDouble()))
      min != null -> CriteriaCondition(CriteriaField.CHAT_GROUP_MEMBER_COUNT, CriteriaOperator.GTE, CriteriaValue.Number(min.toDouble()))
      else -> CriteriaCondition(CriteriaField.CHAT_GROUP_MEMBER_COUNT, CriteriaOperator.LTE, CriteriaValue.Number(max!!.toDouble()))
    }
  }

  private fun MatchGroup.isDirectGroup(): Boolean {
    val only = conditions.singleOrNull() ?: return false
    return only.knownField == CriteriaField.CHAT_TYPE && only.knownOperator == CriteriaOperator.IS_ANY_OF &&
      (only.value as? CriteriaValue.TextList)?.values?.toSet() == DIRECT_TYPES.toSet()
  }

  private fun MatchGroup.isGroupChatsGroup(): Boolean {
    val type = conditions.firstOrNull() ?: return false
    if (type.knownField != CriteriaField.CHAT_TYPE || type.knownOperator != CriteriaOperator.IS || type.value != CriteriaValue.Text(ChatType.GROUP)) return false
    return when (conditions.size) {
      1 -> true
      2 -> conditions[1].toGroupSizeRule() != null
      else -> false
    }
  }

  private fun CriteriaCondition.toGroupSizeRule(): GroupSizeRule? {
    if (knownField != CriteriaField.CHAT_GROUP_MEMBER_COUNT) return null
    val v = value
    return when {
      knownOperator == CriteriaOperator.GTE && v is CriteriaValue.Number -> v.value.toWholeInt()?.let { GroupSizeRule(minMembers = it) }
      knownOperator == CriteriaOperator.LTE && v is CriteriaValue.Number -> v.value.toWholeInt()?.let { GroupSizeRule(maxMembers = it) }
      knownOperator == CriteriaOperator.BETWEEN && v is CriteriaValue.Range -> {
        val min = v.min?.let { it.toWholeInt() ?: return null }
        val max = v.max?.let { it.toWholeInt() ?: return null }
        GroupSizeRule(min, max).takeIf { it.isBounded }
      }

      else -> null
    }
  }

  private fun Double.toWholeInt(): Int? = if (this == Math.rint(this) && this in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()) toInt() else null
}
