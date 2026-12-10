/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.components.settings.app.chats.folders

import android.app.Application
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.thoughtcrime.securesms.database.ChatFolderTables
import org.thoughtcrime.securesms.database.SignalDatabase

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class ChatFoldersRepositoryFailureTest {
  @After fun cleanup() = unmockkAll()

  @Test fun failedRowSaveDoesNotWriteLocalRule() {
    val table = mockk<ChatFolderTables>()
    mockkObject(SignalDatabase, CollieChatFolderRulesStore)
    every { SignalDatabase.chatFolders } returns table
    every { table.createFolder(any()) } throws IllegalStateException("create failed")
    every { table.updateFolder(any()) } throws IllegalStateException("update failed")
    val folder = ChatFolderRecord(name = "Small", showGroupChats = true, groupSizeRule = CollieGroupSizeRule(maxMembers = 6))

    assertThrows(IllegalStateException::class.java) { ChatFoldersRepository.createFolder(folder, emptySet(), emptySet()) }
    assertThrows(IllegalStateException::class.java) { ChatFoldersRepository.updateFolder(folder, emptySet(), emptySet()) }
    verify(exactly = 0) { CollieChatFolderRulesStore.setGroupSizeRule(any(), any()) }
    verify(exactly = 0) { CollieChatFolderRulesStore.setFolderRules(any(), any(), any()) }
  }
}
