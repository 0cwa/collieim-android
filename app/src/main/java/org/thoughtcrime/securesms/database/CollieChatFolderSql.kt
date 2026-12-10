/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import org.signal.core.util.readToList
import org.signal.core.util.requireBoolean
import org.signal.core.util.requireInt
import org.signal.core.util.requireLong
import org.signal.core.util.requireString
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.collie.criteria.CollieCriteriaSpec
import org.thoughtcrime.securesms.collie.criteria.FolderResolver
import org.thoughtcrime.securesms.collie.criteria.SortDirection
import org.thoughtcrime.securesms.collie.criteria.SortKey
import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFolderRecord
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieChatFacts
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieChatFolderEvaluator
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieChatFolderRulesStore
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieGroupSizeRule
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.recipients.Recipient

/**
 * SQL for smart chat tabs, used by [ThreadTable]'s folder queries. Mirrors [CollieChatFolderEvaluator].
 */
object CollieChatFolderSql {

  /** Unread count carried by the empty-folder row when an uncategorized tab is empty because every chat has a tab. */
  const val ORGANIZED_EMPTY_MARKER = 1

  private const val THREAD = ThreadTable.TABLE_NAME
  private const val RECIPIENT = RecipientTable.TABLE_NAME
  private const val GROUP = GroupTable.TABLE_NAME
  private const val MEMBERSHIP = GroupTable.MembershipTable.TABLE_NAME

  /** Active full members of the thread's group, self included. `group_membership` holds only full members. */
  private val ACTIVE_MEMBER_COUNT =
    "(SELECT COUNT(*) FROM $MEMBERSHIP WHERE $MEMBERSHIP.${GroupTable.MembershipTable.GROUP_ID} = $RECIPIENT.${RecipientTable.GROUP_ID})"

  private val IS_GROUP_V2 = "$RECIPIENT.${RecipientTable.TYPE} = ${RecipientTable.RecipientType.GV2.id}"

  private val CHAT_TITLE_EXPR =
    "COALESCE(NULLIF($GROUP.${GroupTable.TITLE}, ''), NULLIF($RECIPIENT.${RecipientTable.NICKNAME_JOINED_NAME}, ''), NULLIF($RECIPIENT.${RecipientTable.SYSTEM_JOINED_NAME}, ''), NULLIF($RECIPIENT.${RecipientTable.PROFILE_JOINED_NAME}, ''), NULLIF($RECIPIENT.${RecipientTable.USERNAME}, ''), NULLIF($RECIPIENT.${RecipientTable.E164}, ''))"

  /**
   * The group branch of a folder: every v2 group, or with [rule], the v2 groups whose active member count is known
   * and inside the bounds.
   */
  fun groupChatsCondition(rule: CollieGroupSizeRule?): String {
    if (!CollieFlags.smartChatTabs || rule == null) {
      return IS_GROUP_V2
    }

    val conditions = mutableListOf(IS_GROUP_V2, "$ACTIVE_MEMBER_COUNT > 0")
    rule.minMembers?.let { conditions += "$ACTIVE_MEMBER_COUNT >= $it" }
    rule.maxMembers?.let { conditions += "$ACTIVE_MEMBER_COUNT <= $it" }
    return conditions.joinToString(" AND ")
  }

  /** Whether [folder] is the built-in tab while it shows only uncategorized chats. */
  @JvmStatic
  fun isUncategorizedCatchAll(folder: ChatFolderRecord?): Boolean {
    return CollieFlags.smartChatTabs && folder != null && folder.folderType == ChatFolderRecord.FolderType.ALL && CollieChatFolderRulesStore.catchAll().isUncategorized
  }

  /** Whether [folder]'s criteria sort mixes pinned chats into the main sorted list instead of keeping pinned chats first. */
  @JvmStatic
  fun isPinnedFirstDisabled(folder: ChatFolderRecord?): Boolean {
    return CollieFlags.smartChatTabs &&
      CollieFlags.criteriaRuleBuilder &&
      folder != null &&
      folder.folderType != ChatFolderRecord.FolderType.ALL &&
      folder.criteria?.sort?.pinnedFirst == false
  }

  /**
   * SQL condition (`AND ...`) for a folder whose membership is defined by device-local advanced [ChatFolderRecord.criteria].
   * Evaluates [folder] over active unarchived chats with folder exceptions, visibility filters, and `chat.inFolder` cycle guard.
   */
  fun criteriaQuery(
    folder: ChatFolderRecord,
    allFolders: List<ChatFolderRecord> = SignalDatabase.chatFolders.getCurrentChatFolders(),
    facts: List<CollieChatFacts> = loadChatFacts(includeAllActive = true),
    resolver: FolderResolver? = null
  ): String {
    if (!CollieFlags.smartChatTabs || !CollieFlags.criteriaRuleBuilder || folder.criteria == null) {
      return ""
    }

    val effectiveResolver = resolver ?: CollieChatFolderEvaluator.folderResolver(allFolders)
    val matchingIds = facts
      .asSequence()
      .filter { CollieChatFolderEvaluator.matches(folder, it, effectiveResolver) }
      .map { it.threadId }
      .toList()

    return if (matchingIds.isEmpty()) {
      "AND (0)"
    } else {
      "AND ($THREAD.${ThreadTable.ID} IN (${matchingIds.joinToString(",")}))"
    }
  }

  /**
   * Optional SQL `ORDER BY` clause for [criteria]'s [CollieCriteriaSpec.sort], matching [org.thoughtcrime.securesms.collie.criteria.CriteriaSorter].
   * Returns null when the default conversation list order (`date DESC`) already applies.
   */
  fun orderBy(criteria: CollieCriteriaSpec?): String? {
    val isAlphabetical = criteria?.sort?.knownKey == SortKey.ALPHABETICAL
    return orderBy(
      criteria = criteria,
      selfRecipientId = if (isAlphabetical) runCatching { Recipient.self().id.toLong() }.getOrNull() else null,
      noteToSelfTitle = if (isAlphabetical) runCatching { AppDependencies.application.getString(R.string.note_to_self) }.getOrNull() else null
    )
  }

  internal fun orderBy(
    criteria: CollieCriteriaSpec?,
    selfRecipientId: Long?,
    noteToSelfTitle: String?
  ): String? {
    if (!CollieFlags.smartChatTabs || !CollieFlags.criteriaRuleBuilder || criteria == null) {
      return null
    }
    val sort = criteria.sort
    val key = sort.knownKey?.takeUnless { it == SortKey.DEFAULT } ?: SortKey.LAST_ACTIVITY
    val dir = if (sort.direction == SortDirection.ASC) "ASC" else "DESC"
    return when (key) {
      SortKey.LAST_ACTIVITY -> if (sort.direction == SortDirection.DESC) {
        null
      } else {
        "CASE WHEN COALESCE($THREAD.${ThreadTable.DATE}, 0) <= 0 THEN 1 ELSE 0 END ASC, $THREAD.${ThreadTable.DATE} ASC, $THREAD.${ThreadTable.ID} ASC"
      }
      SortKey.UNREAD_FIRST -> "($THREAD.${ThreadTable.UNREAD_COUNT} > 0 OR $THREAD.${ThreadTable.READ} = ${ThreadTable.ReadStatus.ForcedUnread.serialize()}) DESC, $THREAD.${ThreadTable.DATE} DESC, $THREAD.${ThreadTable.ID} ASC"
      SortKey.ALPHABETICAL -> {
        val titleExpr = chatTitleSqlExpr(selfRecipientId, noteToSelfTitle)
        "CASE WHEN $titleExpr IS NULL THEN 1 ELSE 0 END ASC, LOWER($titleExpr) $dir, $THREAD.${ThreadTable.DATE} DESC, $THREAD.${ThreadTable.ID} ASC"
      }
      SortKey.GROUP_SIZE -> {
        val sizeExpr = "CASE WHEN $IS_GROUP_V2 AND $ACTIVE_MEMBER_COUNT > 0 THEN $ACTIVE_MEMBER_COUNT ELSE NULL END"
        "CASE WHEN $sizeExpr IS NULL THEN 1 ELSE 0 END ASC, $sizeExpr $dir, $THREAD.${ThreadTable.DATE} DESC, $THREAD.${ThreadTable.ID} ASC"
      }
      else -> null
    }
  }

  internal fun chatTitleSqlExpr(selfRecipientId: Long?, noteToSelfTitle: String?): String {
    if (selfRecipientId == null || noteToSelfTitle.isNullOrBlank()) {
      return CHAT_TITLE_EXPR
    }
    val escaped = noteToSelfTitle.replace("\u0000", "").replace("'", "''")
    return "CASE WHEN $THREAD.${ThreadTable.RECIPIENT_ID} = $selfRecipientId THEN '$escaped' ELSE $CHAT_TITLE_EXPR END"
  }

  /**
   * The condition for the built-in tab, in the form `AND ...` like other folder queries: empty in stock mode, else
   * no categorizing folder may match. [folderQuery] builds a folder's own `AND ...` condition.
   */
  fun catchAllQuery(folderQuery: (ChatFolderRecord) -> String): String {
    if (!CollieFlags.smartChatTabs || !CollieChatFolderRulesStore.catchAll().isUncategorized) {
      return ""
    }

    val allFolders = SignalDatabase.chatFolders.getCurrentChatFolders()
    return catchAllQuery(
      allFolders = allFolders,
      factsProvider = { loadChatFacts(includeAllActive = true) },
      folderQuery = folderQuery
    )
  }

  internal fun catchAllQuery(
    allFolders: List<ChatFolderRecord>,
    factsProvider: () -> List<CollieChatFacts>,
    folderQuery: (ChatFolderRecord) -> String
  ): String {
    if (!CollieFlags.smartChatTabs || !CollieChatFolderRulesStore.catchAll().isUncategorized) {
      return ""
    }

    val categorizing = CollieChatFolderEvaluator.categorizingFolders(allFolders)
    val criteriaFolders = if (CollieFlags.criteriaRuleBuilder) {
      categorizing.filter { it.criteria != null }
    } else {
      emptyList()
    }
    val legacyFolders = if (CollieFlags.criteriaRuleBuilder) {
      categorizing.filter { it.criteria == null }
    } else {
      categorizing
    }

    val clauses = mutableListOf<String>()
    if (criteriaFolders.isNotEmpty()) {
      val facts = factsProvider()
      val resolver = CollieChatFolderEvaluator.folderResolver(allFolders)
      val matchedThreadIds = LinkedHashSet<Long>()
      for (folder in criteriaFolders) {
        for (chat in facts) {
          if (CollieChatFolderEvaluator.matches(folder, chat, resolver)) {
            matchedThreadIds += chat.threadId
          }
        }
      }
      if (matchedThreadIds.isNotEmpty()) {
        clauses += "AND ($THREAD.${ThreadTable.ID} NOT IN (${matchedThreadIds.joinToString(",")}))"
      }
    }

    for (folder in legacyFolders) {
      clauses += "AND NOT COALESCE((1 ${folderQuery(folder)}), 0)"
    }

    return clauses.joinToString(separator = " ")
  }

  internal fun resolveChatTitle(rawTitle: String?, isSelf: Boolean, noteToSelfTitle: String?): String? {
    return if (isSelf && !noteToSelfTitle.isNullOrBlank()) noteToSelfTitle else rawTitle
  }

  /** Facts for every chat the conversation list shows (or every active unarchived chat when [includeAllActive] is true). */
  fun loadChatFacts(includeAllActive: Boolean = false): List<CollieChatFacts> {
    if (!CollieFlags.smartChatTabs) {
      return emptyList()
    }
    val now = System.currentTimeMillis()
    val selfRecipientId = runCatching { Recipient.self().id.toLong() }.getOrNull()
    val noteToSelfTitle = runCatching { AppDependencies.application.getString(R.string.note_to_self) }.getOrNull()
    val visibilityFilter = if (includeAllActive) {
      ""
    } else {
      "AND ($THREAD.${ThreadTable.MEANINGFUL_MESSAGES} != 0 OR $THREAD.${ThreadTable.PINNED_ORDER} NOT NULL)"
    }
    //language=sql
    val query = """
      SELECT
        $THREAD.${ThreadTable.ID} AS thread_id,
        $THREAD.${ThreadTable.RECIPIENT_ID} AS thread_recipient_id,
        $RECIPIENT.${RecipientTable.TYPE} AS recipient_type,
        CASE WHEN $IS_GROUP_V2 THEN $ACTIVE_MEMBER_COUNT ELSE 0 END AS member_count,
        ($THREAD.${ThreadTable.UNREAD_COUNT} > 0 OR $THREAD.${ThreadTable.READ} = ${ThreadTable.ReadStatus.ForcedUnread.serialize()}) AS is_unread,
        COALESCE($THREAD.${ThreadTable.UNREAD_SELF_MENTION_COUNT}, 0) > 0 AS has_unread_mention,
        COALESCE($RECIPIENT.${RecipientTable.MUTE_UNTIL} >= $now, 0) AS is_muted,
        ($THREAD.${ThreadTable.PINNED_ORDER} IS NOT NULL) AS is_pinned,
        (NULLIF($RECIPIENT.${RecipientTable.SYSTEM_CONTACT_URI}, '') IS NOT NULL) AS is_in_contacts,
        (COALESCE($RECIPIENT.${RecipientTable.MESSAGE_EXPIRATION_TIME}, 0) > 0 OR COALESCE($THREAD.${ThreadTable.EXPIRES_IN}, 0) > 0) AS has_disappearing_timer,
        COALESCE($THREAD.${ThreadTable.DATE}, 0) AS last_activity_ms,
        $CHAT_TITLE_EXPR AS chat_title
      FROM $THREAD
        LEFT OUTER JOIN $RECIPIENT ON $THREAD.${ThreadTable.RECIPIENT_ID} = $RECIPIENT.${RecipientTable.ID}
        LEFT OUTER JOIN $GROUP ON $THREAD.${ThreadTable.RECIPIENT_ID} = $GROUP.${GroupTable.RECIPIENT_ID}
      WHERE
        $THREAD.${ThreadTable.ACTIVE} = 1 AND
        $THREAD.${ThreadTable.ARCHIVED} = 0
        $visibilityFilter
    """

    return SignalDatabase.threads.readableDatabase.rawQuery(query, null).readToList { cursor ->
      val recipientId = cursor.requireLong("thread_recipient_id")
      val isSelf = selfRecipientId != null && recipientId == selfRecipientId
      val kind = when (cursor.requireInt("recipient_type")) {
        RecipientTable.RecipientType.INDIVIDUAL.id -> CollieChatFacts.Kind.INDIVIDUAL
        RecipientTable.RecipientType.GV2.id -> CollieChatFacts.Kind.GROUP_V2
        else -> CollieChatFacts.Kind.OTHER
      }
      CollieChatFacts(
        threadId = cursor.requireLong("thread_id"),
        recipientId = recipientId,
        kind = kind,
        activeMemberCount = cursor.requireInt("member_count"),
        isUnread = cursor.requireBoolean("is_unread"),
        isMuted = cursor.requireBoolean("is_muted"),
        title = resolveChatTitle(
          rawTitle = cursor.requireString("chat_title"),
          isSelf = isSelf,
          noteToSelfTitle = noteToSelfTitle
        ),
        hasUnreadMention = cursor.requireBoolean("has_unread_mention"),
        isPinned = cursor.requireBoolean("is_pinned"),
        isInContacts = cursor.requireBoolean("is_in_contacts"),
        hasDisappearingTimer = cursor.requireBoolean("has_disappearing_timer"),
        lastActivityMs = cursor.requireLong("last_activity_ms").takeIf { it > 0L },
        isSelf = isSelf
      )
    }
  }
}
