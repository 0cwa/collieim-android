/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.collie.criteria

import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFolderRecord
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieChatFacts
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieGroupSizeRule
import org.thoughtcrime.securesms.flags.CollieFlags

/** Adapts the landed folder record after its device-local overlay has been joined to it. */
object SmartChatTabsCriteriaBridge {
  /** ALL may be an uncategorized catch-all and requires the complete folder set. */
  fun fromRecord(record: ChatFolderRecord): ChatFolderCriteria? {
    if (!CollieFlags.criteriaRuleBuilder || record.folderType == ChatFolderRecord.FolderType.ALL) return null
    return ChatFolderCriteriaAdapter.fromChatFolderConfig(
      SmartChatFolderConfig(
        includeAllIndividualChats = record.showIndividualChats,
        includeAllGroupChats = record.showGroupChats,
        // A non-null unbounded legacy rule still rejects groups with unknown member counts.
        groupSizeRule = record.groupSizeRule?.let { GroupSizeRule(it.minMembers ?: if (it.maxMembers == null) 1 else null, it.maxMembers) },
        includedChats = record.includedChats.map(Long::toString),
        excludedChats = record.excludedChats.map(Long::toString),
        showOnlyUnread = record.showUnread,
        showMutedChats = record.showMutedChats
      )
    )
  }

  /** Retain the original record and local overlay as the persistence source of truth. */
  fun applyToRecord(criteria: ChatFolderCriteria, original: ChatFolderRecord): ChatFolderRecord? {
    if (!CollieFlags.criteriaRuleBuilder || original.folderType == ChatFolderRecord.FolderType.ALL) return null
    val config = ChatFolderCriteriaAdapter.toChatFolderConfig(criteria) ?: return null
    val included = config.includedChats.map { it.toLongOrNull() ?: return null }
    val excluded = config.excludedChats.map { it.toLongOrNull() ?: return null }
    val originalSize = fromRecord(original)?.originalConfig?.groupSizeRule
    return original.copy(
      showIndividualChats = config.includeAllIndividualChats,
      showGroupChats = config.includeAllGroupChats,
      groupSizeRule = if (config.groupSizeRule == originalSize) original.groupSizeRule else config.groupSizeRule?.let { CollieGroupSizeRule(it.minMembers, it.maxMembers) },
      includedChats = included,
      excludedChats = excluded,
      showUnread = config.showOnlyUnread,
      showMutedChats = config.showMutedChats
    )
  }

  fun item(facts: CollieChatFacts): ChatCriteriaItem = ChatCriteriaItem(
    id = facts.threadId.toString(),
    type = when {
      facts.kind == CollieChatFacts.Kind.INDIVIDUAL && facts.isSelf -> ChatType.NOTE_TO_SELF
      facts.kind == CollieChatFacts.Kind.INDIVIDUAL -> ChatType.DIRECT
      facts.kind == CollieChatFacts.Kind.GROUP_V2 -> ChatType.GROUP
      else -> "other"
    },
    title = facts.title,
    groupMemberCount = if (facts.kind == CollieChatFacts.Kind.GROUP_V2 && facts.activeMemberCount > 0) facts.activeMemberCount else null,
    isUnread = facts.isUnread,
    hasUnreadMention = facts.hasUnreadMention,
    isMuted = facts.isMuted,
    isPinned = facts.isPinned,
    isInContacts = facts.isInContacts,
    hasDisappearingTimer = facts.hasDisappearingTimer,
    lastActivityMs = facts.lastActivityMs
  )
}
