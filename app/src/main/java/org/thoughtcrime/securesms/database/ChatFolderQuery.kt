/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import org.thoughtcrime.securesms.collie.criteria.CollieCriteriaSpec
import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFolderRecord
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieGroupSizeRule

/**
 * The parts of a [ChatFolderRecord] that decide which threads it contains. Thread queries are built from this, so two
 * folders with equal queries always list the same threads.
 */
data class ChatFolderQuery(
  val id: Long,
  val folderType: ChatFolderRecord.FolderType,
  val includedChats: List<Long>,
  val excludedChats: List<Long>,
  val showUnread: Boolean,
  val showMutedChats: Boolean,
  val showIndividualChats: Boolean,
  val showGroupChats: Boolean,
  /** Collie: device-local group-size rule, which narrows the threads a folder contains. */
  val groupSizeRule: CollieGroupSizeRule?,
  /** Collie: device-local advanced criteria, which decide the threads a folder contains. */
  val criteria: CollieCriteriaSpec?
) {
  companion object {
    fun from(folder: ChatFolderRecord): ChatFolderQuery {
      return ChatFolderQuery(
        id = folder.id,
        folderType = folder.folderType,
        includedChats = folder.includedChats,
        excludedChats = folder.excludedChats,
        showUnread = folder.showUnread,
        showMutedChats = folder.showMutedChats,
        showIndividualChats = folder.showIndividualChats,
        showGroupChats = folder.showGroupChats,
        groupSizeRule = folder.groupSizeRule,
        criteria = folder.criteria
      )
    }
  }
}
