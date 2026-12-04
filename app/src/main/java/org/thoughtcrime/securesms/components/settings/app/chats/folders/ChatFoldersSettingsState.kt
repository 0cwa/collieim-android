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

/** Collie rule edits must remain protected even while the folder name is empty or a bound is invalid. */
internal fun ChatFoldersSettingsState.hasUnsavedCollieRuleChanges(): Boolean {
  return currentFolder.folderRecord.showIndividualChats != originalFolder.folderRecord.showIndividualChats ||
    collieGroupRuleDraft != CollieGroupRuleDraft.from(originalFolder.folderRecord)
}

/** Returning from chat selection must not reload over edits to the folder or its raw rule draft. */
internal fun ChatFoldersSettingsState.shouldInitializeFolder(): Boolean {
  val original = originalFolder.folderRecord
  val current = currentFolder.folderRecord
  // New-folder defaults are created independently and therefore have different generated IDs.
  val comparableOriginal = if (original.id == -1L && current.id == -1L) original.copy(chatFolderId = current.chatFolderId) else original
  return comparableOriginal == current &&
    originalFolder.includedRecipients == currentFolder.includedRecipients &&
    originalFolder.excludedRecipients == currentFolder.excludedRecipients &&
    collieGroupRuleDraft == CollieGroupRuleDraft.from(original)
}
