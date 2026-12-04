package org.thoughtcrime.securesms.components.settings.app.chats.folders

import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.contacts.paged.ChatType

/**
 * Information about chat folders. Used in [ChatFoldersViewModel].
 */
data class ChatFoldersSettingsState(
  val folders: List<ChatFolderRecord> = emptyList(),
  val suggestedFolders: List<ChatFolderRecord> = emptyList(),
  val originalFolder: ChatFolder = ChatFolder(),
  val currentFolder: ChatFolder = ChatFolder(),
  val showDeleteDialog: Boolean = false,
  val showConfirmationDialog: Boolean = false,
  val pendingIncludedRecipients: Set<RecipientId> = emptySet(),
  val pendingExcludedRecipients: Set<RecipientId> = emptySet(),
  val pendingChatTypes: Set<ChatType> = emptySet(),
  /** Collie: the group chat choice being edited for [currentFolder]. */
  val collieGroupRuleDraft: CollieGroupRuleDraft = CollieGroupRuleDraft(),
  /** Collie: the chats the conversation list shows, for the live match count. */
  val collieChatFacts: List<CollieChatFacts> = emptyList(),
  /** Collie: the built-in tab's settings and how many chats it would show while uncategorized. */
  val collieCatchAll: CollieCatchAllConfig = CollieCatchAllConfig(),
  val collieUncategorizedCount: Int = 0
)
