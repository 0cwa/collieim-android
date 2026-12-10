package org.thoughtcrime.securesms.components.settings.app.chats.folders

import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.storage.StorageSyncHelper

/**
 * Repository for chat folders that handles creation, deletion, listing, etc.,
 */
object ChatFoldersRepository {

  fun getCurrentFolders(): List<ChatFolderRecord> {
    return SignalDatabase.chatFolders.getCurrentChatFolders()
  }

  fun getUnreadCountAndEmptyAndMutedStatusForFolders(folders: List<ChatFolderRecord>): HashMap<Long, Triple<Int, Boolean, Boolean>> {
    return SignalDatabase.chatFolders.getUnreadCountAndEmptyAndMutedStatusForFolders(folders)
  }

  fun createFolder(folder: ChatFolderRecord, includedRecipients: Set<Recipient>, excludedRecipients: Set<Recipient>) {
    val includedChats = includedRecipients.map { recipient -> SignalDatabase.threads.getOrCreateThreadIdFor(recipient) }
    val excludedChats = excludedRecipients.map { recipient -> SignalDatabase.threads.getOrCreateThreadIdFor(recipient) }
    val updatedFolder = folder.copy(
      includedChats = includedChats,
      excludedChats = excludedChats
    )

    SignalDatabase.chatFolders.createFolder(updatedFolder)
    if (CollieFlags.smartChatTabs) {
      saveLocalRules(updatedFolder)
    }
    StorageSyncHelper.scheduleSyncForDataChange()
  }

  fun updateFolder(folder: ChatFolderRecord, includedRecipients: Set<Recipient>, excludedRecipients: Set<Recipient>) {
    val includedChats = includedRecipients.map { recipient -> SignalDatabase.threads.getOrCreateThreadIdFor(recipient) }
    val excludedChats = excludedRecipients.map { recipient -> SignalDatabase.threads.getOrCreateThreadIdFor(recipient) }
    val updatedFolder = folder.copy(
      includedChats = includedChats,
      excludedChats = excludedChats
    )

    SignalDatabase.chatFolders.updateFolder(updatedFolder)
    if (CollieFlags.smartChatTabs) {
      saveLocalRules(updatedFolder)
    }
    scheduleSync(updatedFolder.id)
  }

  fun deleteFolder(folder: ChatFolderRecord) {
    SignalDatabase.chatFolders.deleteChatFolder(folder)
    scheduleSync(folder.id)
  }

  fun updatePositions(folders: List<ChatFolderRecord>) {
    SignalDatabase.chatFolders.updatePositions(folders)
    folders.forEach { scheduleSync(it.id) }
  }

  fun getFolder(id: Long): ChatFolderRecord {
    return SignalDatabase.chatFolders.getChatFolder(id)!!
  }

  fun getFolderCount(): Int {
    return SignalDatabase.chatFolders.getFolderCount()
  }

  /**
   * Saves the catch-all tab settings. The first switch to uncategorized moves the tab after the other folders when it
   * still sits first, so the person's own tabs lead.
   */
  fun saveCatchAll(config: CollieCatchAllConfig) {
    if (!CollieFlags.smartChatTabs) return
    val overlay = CollieChatFolderRulesStore.overlay()
    val shouldMoveAllChatsLast = !overlay.hasUsedUncategorized && !overlay.catchAll.isUncategorized && config.isUncategorized
    CollieChatFolderRulesStore.setCatchAll(config)
    if (shouldMoveAllChatsLast) {
      val folders = getCurrentFolders()
      val allChats = folders.firstOrNull { it.folderType == ChatFolderRecord.FolderType.ALL }
      if (allChats != null && folders.size > 1 && folders.first() == allChats) {
        val reordered = (folders - allChats + allChats).mapIndexed { index, folder -> folder.copy(position = index) }
        updatePositions(reordered)
      }
    }
  }

  private fun saveLocalRules(folder: ChatFolderRecord) {
    if (CollieFlags.criteriaRuleBuilder) {
      CollieChatFolderRulesStore.setFolderRules(folder.chatFolderId, folder.collieRuleToStore(), folder.criteria)
    } else {
      CollieChatFolderRulesStore.setGroupSizeRule(folder.chatFolderId, folder.collieRuleToStore())
    }
  }

  /** The folder's rule as stored: a rule only applies while the folder includes groups. */
  private fun ChatFolderRecord.collieRuleToStore(): CollieGroupSizeRule? = groupSizeRule.takeIf { showGroupChats }

  private fun scheduleSync(id: Long) {
    SignalDatabase.chatFolders.markNeedsSync(id)
    StorageSyncHelper.scheduleSyncForDataChange()
  }
}
