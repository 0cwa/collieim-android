package org.thoughtcrime.securesms.grouphub

import org.signal.core.models.recipients.RecipientId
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

/** Resolve only existing Signal group conversations and use their current local group state. */
internal fun loadGroupHubChats(): List<GroupHubChat> {
  val self = Recipient.self()
  return SignalDatabase.groups.queryGroupsByTitle("", includeInactive = false, excludeV1 = false, excludeMms = true).use { groups ->
    buildList {
      while (true) {
        val group = groups.getNext() ?: break
        val threadId = SignalDatabase.threads.getThreadIdIfExistsFor(group.recipientId)
        if (!group.isActive || threadId <= 0L) continue
        val level = group.memberLevel(self)
        if (!level.isInGroup) continue

        val inviteLink = if (group.isGroupLinkEnabled) {
          val properties = group.requireV2GroupProperties()
          GroupInviteLinkUrl.forGroup(properties.groupMasterKey, properties.decryptedGroup).url
        } else {
          null
        }
        val threadRecord = SignalDatabase.threads.getThreadRecord(threadId)
        add(
          GroupHubChat(
            id = group.id.toString(),
            recipientId = group.recipientId,
            threadId = threadId,
            name = group.title?.takeIf(String::isNotBlank),
            canBeGeneral = group.isV2Group,
            canPost = !group.isAnnouncementGroup || level == GroupTable.MemberLevel.ADMINISTRATOR,
            inviteLink = inviteLink,
            unreadCount = threadRecord?.unreadCount?.coerceAtLeast(0) ?: 0,
            isForcedUnread = threadRecord?.read == ThreadTable.ReadStatus.ForcedUnread
          )
        )
      }
    }
  }
}
