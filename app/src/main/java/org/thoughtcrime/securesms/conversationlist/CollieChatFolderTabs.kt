/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversationlist

import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFolderRecord
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieCatchAllConfig
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieChatFolderEvaluator
import org.thoughtcrime.securesms.conversationlist.model.ConversationFilter
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.flags.CollieFlags

/**
 * Which folder tabs the conversation list shows and selects once the catch-all tab can hide itself. With the stock
 * catch-all settings every folder shows and selection behaves as in Signal.
 */
object CollieChatFolderTabs {

  /** The folders to show as tabs: the catch-all tab drops out while it is set to hide and has no chats. */
  fun visibleFolders(folders: List<ChatFolderRecord>, catchAll: CollieCatchAllConfig): List<ChatFolderRecord> {
    if (!CollieFlags.smartChatTabs || !catchAll.isUncategorized || !catchAll.hideWhenEmpty) {
      return folders
    }

    val allChats = folders.firstOrNull { it.folderType == ChatFolderRecord.FolderType.ALL } ?: return folders
    val uncategorizedCount = SignalDatabase.threads.getUnarchivedConversationListCount(ConversationFilter.OFF, allChats)
    return CollieChatFolderEvaluator.visibleTabs(folders, { it.folderType == ChatFolderRecord.FolderType.ALL }, catchAll, uncategorizedCount)
  }

  /**
   * The folder to select when [currentId] was selected. A hidden or deleted tab gives way to the first visible tab;
   * with no visible tabs the hidden catch-all tab stays selected so the list still has a source.
   */
  fun selectedFolderId(visible: List<ChatFolderRecord>, folders: List<ChatFolderRecord>, currentId: Long): Long? {
    if (!CollieFlags.smartChatTabs) {
      return if (currentId == -1L) folders.firstOrNull()?.id else currentId
    }
    if (currentId == -1L) {
      return visible.firstOrNull()?.id ?: folders.firstOrNull { it.folderType == ChatFolderRecord.FolderType.ALL }?.id
    }
    if (visible.size == folders.size) {
      // Nothing hidden: Signal's own selection.
      return currentId
    }

    return CollieChatFolderEvaluator.selectTab(visible, currentId) { it.id }?.id
      ?: folders.firstOrNull { it.folderType == ChatFolderRecord.FolderType.ALL }?.id
      ?: currentId
  }

  /** The custom name for the catch-all tab while it shows uncategorized chats, or null for any other tab. */
  fun catchAllName(folder: ChatFolderRecord, catchAll: CollieCatchAllConfig): String? {
    return if (CollieFlags.smartChatTabs && folder.folderType == ChatFolderRecord.FolderType.ALL && catchAll.isUncategorized) catchAll.customName else null
  }
}
