/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import org.signal.core.util.readToList
import org.signal.core.util.requireBoolean
import org.signal.core.util.requireInt
import org.signal.core.util.requireLong
import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFolderRecord
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieChatFacts
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieChatFolderEvaluator
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieChatFolderRulesStore
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieGroupSizeRule
import org.thoughtcrime.securesms.flags.CollieFlags

/**
 * SQL for smart chat tabs, used by [ThreadTable]'s folder queries. Mirrors [CollieChatFolderEvaluator].
 */
object CollieChatFolderSql {

  /** Unread count carried by the empty-folder row when an uncategorized tab is empty because every chat has a tab. */
  const val ORGANIZED_EMPTY_MARKER = 1

  private const val THREAD = ThreadTable.TABLE_NAME
  private const val RECIPIENT = RecipientTable.TABLE_NAME
  private const val MEMBERSHIP = GroupTable.MembershipTable.TABLE_NAME

  /** Active full members of the thread's group, self included. `group_membership` holds only full members. */
  private val ACTIVE_MEMBER_COUNT =
    "(SELECT COUNT(*) FROM $MEMBERSHIP WHERE $MEMBERSHIP.${GroupTable.MembershipTable.GROUP_ID} = $RECIPIENT.${RecipientTable.GROUP_ID})"

  private val IS_GROUP_V2 = "$RECIPIENT.${RecipientTable.TYPE} = ${RecipientTable.RecipientType.GV2.id}"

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

  /**
   * The condition for the built-in tab, in the form `AND ...` like other folder queries: empty in stock mode, else
   * no categorizing folder may match. [folderQuery] builds a folder's own `AND ...` condition.
   */
  fun catchAllQuery(folderQuery: (ChatFolderRecord) -> String): String {
    if (!CollieFlags.smartChatTabs || !CollieChatFolderRulesStore.catchAll().isUncategorized) {
      return ""
    }

    val categorizing = CollieChatFolderEvaluator.categorizingFolders(SignalDatabase.chatFolders.getCurrentChatFolders())
    return categorizing.joinToString(separator = " ") { folder -> "AND NOT COALESCE((1 ${folderQuery(folder)}), 0)" }
  }

  /** Facts for every chat the conversation list shows, for live previews of folder rules. */
  fun loadChatFacts(): List<CollieChatFacts> {
    if (!CollieFlags.smartChatTabs) {
      return emptyList()
    }
    val now = System.currentTimeMillis()
    //language=sql
    val query = """
      SELECT
        $THREAD.${ThreadTable.ID} AS thread_id,
        $THREAD.${ThreadTable.RECIPIENT_ID} AS thread_recipient_id,
        $RECIPIENT.${RecipientTable.TYPE} AS recipient_type,
        CASE WHEN $IS_GROUP_V2 THEN $ACTIVE_MEMBER_COUNT ELSE 0 END AS member_count,
        ($THREAD.${ThreadTable.UNREAD_COUNT} > 0 OR $THREAD.${ThreadTable.READ} = ${ThreadTable.ReadStatus.ForcedUnread.serialize()}) AS is_unread,
        COALESCE($RECIPIENT.${RecipientTable.MUTE_UNTIL} >= $now, 0) AS is_muted
      FROM $THREAD
        LEFT OUTER JOIN $RECIPIENT ON $THREAD.${ThreadTable.RECIPIENT_ID} = $RECIPIENT.${RecipientTable.ID}
      WHERE
        $THREAD.${ThreadTable.ACTIVE} = 1 AND
        $THREAD.${ThreadTable.ARCHIVED} = 0 AND
        ($THREAD.${ThreadTable.MEANINGFUL_MESSAGES} != 0 OR $THREAD.${ThreadTable.PINNED_ORDER} NOT NULL)
    """

    return SignalDatabase.threads.readableDatabase.rawQuery(query, null).readToList { cursor ->
      val kind = when (cursor.requireInt("recipient_type")) {
        RecipientTable.RecipientType.INDIVIDUAL.id -> CollieChatFacts.Kind.INDIVIDUAL
        RecipientTable.RecipientType.GV2.id -> CollieChatFacts.Kind.GROUP_V2
        else -> CollieChatFacts.Kind.OTHER
      }
      CollieChatFacts(
        threadId = cursor.requireLong("thread_id"),
        recipientId = cursor.requireLong("thread_recipient_id"),
        kind = kind,
        activeMemberCount = cursor.requireInt("member_count"),
        isUnread = cursor.requireBoolean("is_unread"),
        isMuted = cursor.requireBoolean("is_muted")
      )
    }
  }
}
