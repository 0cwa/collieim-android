package org.thoughtcrime.securesms.grouphub

import org.signal.core.database.SqlUtil
import org.signal.core.database.select
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.requireInt
import org.signal.core.util.requireLong
import org.thoughtcrime.securesms.database.GroupTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.ThreadTable
import org.thoughtcrime.securesms.groups.v2.GroupInviteLinkUrl
import org.thoughtcrime.securesms.recipients.Recipient

internal data class GroupHubChat(
  val id: String,
  val recipientId: RecipientId,
  val threadId: Long,
  val name: String?,
  val canBeGeneral: Boolean,
  val canPost: Boolean,
  val inviteLink: String?,
  val unreadCount: Int = 0,
  val isForcedUnread: Boolean = false
)

private data class ActiveGroupCandidate(
  val id: String,
  val recipientId: RecipientId,
  val name: String?,
  val canBeGeneral: Boolean,
  val canPost: Boolean,
  val inviteLink: String?
)

private data class ThreadUnreadState(
  val threadId: Long,
  val unreadCount: Int,
  val isForcedUnread: Boolean
)

/** Resolve only existing Signal group conversations and use their current local group state. */
internal fun loadGroupHubChats(): List<GroupHubChat> {
  val self = Recipient.self()
  val activeGroups = SignalDatabase.groups.queryGroupsByTitle("", includeInactive = false, excludeV1 = false, excludeMms = true).use { groups ->
    buildList {
      while (true) {
        val group = groups.getNext() ?: break
        if (!group.isActive) continue
        val level = group.memberLevel(self)
        if (!level.isInGroup) continue

        val inviteLink = if (group.isGroupLinkEnabled) {
          val properties = group.requireV2GroupProperties()
          GroupInviteLinkUrl.forGroup(properties.groupMasterKey, properties.decryptedGroup).url
        } else {
          null
        }
        add(
          ActiveGroupCandidate(
            id = group.id.toString(),
            recipientId = group.recipientId,
            name = group.title?.takeIf(String::isNotBlank),
            canBeGeneral = group.isV2Group,
            canPost = !group.isAnnouncementGroup || level == GroupTable.MemberLevel.ADMINISTRATOR,
            inviteLink = inviteLink
          )
        )
      }
    }
  }

  if (activeGroups.isEmpty()) return emptyList()

  val threadByRecipient = loadThreadUnreadStates(activeGroups.map { it.recipientId })
  return activeGroups.mapNotNull { group ->
    val thread = threadByRecipient[group.recipientId] ?: return@mapNotNull null
    if (thread.threadId <= 0L) return@mapNotNull null
    GroupHubChat(
      id = group.id,
      recipientId = group.recipientId,
      threadId = thread.threadId,
      name = group.name,
      canBeGeneral = group.canBeGeneral,
      canPost = group.canPost,
      inviteLink = group.inviteLink,
      unreadCount = thread.unreadCount,
      isForcedUnread = thread.isForcedUnread
    )
  }
}

private fun loadThreadUnreadStates(recipientIds: List<RecipientId>): Map<RecipientId, ThreadUnreadState> {
  val forcedUnreadCode = ThreadTable.ReadStatus.ForcedUnread.serialize()
  val result = HashMap<RecipientId, ThreadUnreadState>(recipientIds.size)
  val queries = SqlUtil.buildCollectionQuery(
    ThreadTable.RECIPIENT_ID,
    recipientIds.map { it.serialize() }
  )
  for (query in queries) {
    SignalDatabase.rawDatabase
      .select(
        ThreadTable.ID,
        ThreadTable.RECIPIENT_ID,
        ThreadTable.UNREAD_COUNT,
        ThreadTable.READ
      )
      .from(ThreadTable.TABLE_NAME)
      .where(query.where, query.whereArgs)
      .run()
      .use { cursor ->
        while (cursor.moveToNext()) {
          val threadId = cursor.requireLong(ThreadTable.ID)
          val recipientId = RecipientId.from(cursor.requireLong(ThreadTable.RECIPIENT_ID))
          val unreadCount = cursor.requireInt(ThreadTable.UNREAD_COUNT).coerceAtLeast(0)
          val isForcedUnread = cursor.requireInt(ThreadTable.READ) == forcedUnreadCode
          result[recipientId] = ThreadUnreadState(
            threadId = threadId,
            unreadCount = unreadCount,
            isForcedUnread = isForcedUnread
          )
        }
      }
  }
  return result
}
