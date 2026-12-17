package org.thoughtcrime.securesms.components.settings.app.chats.folders

import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderState
import org.thoughtcrime.securesms.contacts.paged.ChatType
import org.thoughtcrime.securesms.flags.CollieFlags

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
  /** Collie: the rule builder state while editing advanced criteria, or null in simple mode. */
  val collieRuleBuilderState: RuleBuilderState? = null,
  /** Collie: the chats the conversation list shows, for the live match count. */
  val collieChatFacts: List<CollieChatFacts> = emptyList(),
  /** Collie: the built-in tab's settings and how many chats it would show while uncategorized. */
  val collieCatchAll: CollieCatchAllConfig = CollieCatchAllConfig(),
  val collieUncategorizedCount: Int = 0
)

/** Collie rule edits must remain protected even while the folder name is empty or a bound is invalid. */
internal fun ChatFoldersSettingsState.hasUnsavedCollieRuleChanges(): Boolean {
  val original = originalFolder.folderRecord
  val current = currentFolder.folderRecord
  return current.showIndividualChats != original.showIndividualChats ||
    collieGroupRuleDraft != CollieGroupRuleDraft.from(original) ||
    (CollieFlags.criteriaRuleBuilder && current.criteria != original.criteria)
}

/** True when active Collie rules (simple group-size bounds or advanced criteria) cannot be saved yet. */
internal fun ChatFoldersSettingsState.hasCollieRuleProblem(): Boolean {
  if (!CollieFlags.smartChatTabs) return false
  val criteria = currentFolder.folderRecord.criteria
  return if (CollieFlags.criteriaRuleBuilder && criteria != null) {
    val withExceptions = criteria.copy(
      alwaysIncludeIds = currentFolder.includedRecipients.map { it.id.serialize() },
      alwaysExcludeIds = currentFolder.excludedRecipients.map { it.id.serialize() }
    )
    !CollieChatFolderEvaluator.isReadyCriteria(withExceptions)
  } else {
    collieGroupRuleDraft.problem != null
  }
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
