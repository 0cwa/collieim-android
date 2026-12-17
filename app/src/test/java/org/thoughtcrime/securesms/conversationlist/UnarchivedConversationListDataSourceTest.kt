package org.thoughtcrime.securesms.conversationlist

import android.app.Application
import android.database.Cursor
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.paging.PagedDataSource
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFolderRecord
import org.thoughtcrime.securesms.conversationlist.ConversationListDataSource.UnarchivedConversationListDataSource
import org.thoughtcrime.securesms.conversationlist.model.Conversation
import org.thoughtcrime.securesms.conversationlist.model.ConversationFilter
import org.thoughtcrime.securesms.conversationlist.model.ConversationReader
import org.thoughtcrime.securesms.database.CollieChatFolderSql
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.ThreadTable
import org.thoughtcrime.securesms.testutil.MockAppDependenciesRule

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class UnarchivedConversationListDataSourceTest {
  private lateinit var testSubject: UnarchivedConversationListDataSource
  private lateinit var allChatsFolder: ChatFolderRecord
  private lateinit var threadTable: ThreadTable

  @get:Rule
  val appDependencies = MockAppDependenciesRule()

  @Before
  fun setUp() {
    threadTable = mockk<ThreadTable>(relaxed = true)

    mockkStatic(RemoteConfig::class)
    every { RemoteConfig.init() } just runs
    every { RemoteConfig.inlinePinnedChats } returns true

    mockkStatic(CollieChatFolderSql::class)
    every { CollieChatFolderSql.isUncategorizedCatchAll(any()) } returns false
    every { CollieChatFolderSql.isPinnedFirstDisabled(any()) } returns false
    mockkObject(SignalDatabase)
    every { SignalDatabase.threads } returns threadTable

    allChatsFolder = setupAllChatsFolder()
    testSubject = UnarchivedConversationListDataSource(allChatsFolder, ConversationFilter.OFF, false)
  }

  @After
  fun cleanup() {
    unmockkAll()
  }

  @Test
  fun givenNoConversations_whenIGetTotalCount_thenIExpectZero() {
    // WHEN
    val result = testSubject.totalCount

    // THEN
    assertEquals(0, result)
    assertFalse(testSubject.hasConversationFilterFooter())
    assertFalse(testSubject.hasArchivedFooter())
  }

  @Test
  fun givenArchivedConversations_whenIGetTotalCount_thenIExpectOne() {
    // GIVEN
    every { threadTable.getArchivedConversationListCount(ConversationFilter.OFF) } returns 12

    // WHEN
    val result = testSubject.totalCount

    // THEN
    assertEquals(1, result)
    assertFalse(testSubject.hasConversationFilterFooter())
    assertTrue(testSubject.hasArchivedFooter())
  }

  @Test
  fun organizedOtherWithArchivedChatsShowsMessageAndArchiveAcrossPages() {
    every { CollieChatFolderSql.isUncategorizedCatchAll(allChatsFolder) } returns true
    every { threadTable.getUnarchivedConversationListCount(ConversationFilter.OFF, null) } returns 2
    every { threadTable.getArchivedConversationListCount(ConversationFilter.OFF) } returns 3

    assertEquals(2, testSubject.totalCount)
    testSubject.getCursor(0, 1).use { cursor ->
      assertEquals(1, cursor.count)
      cursor.moveToFirst()
      assertEquals("CHAT_FOLDER_EMPTY", cursor.getString(0))
      assertEquals(CollieChatFolderSql.ORGANIZED_EMPTY_MARKER, cursor.getInt(1))
    }
    testSubject.getCursor(1, 1).use { cursor ->
      assertEquals(1, cursor.count)
      cursor.moveToFirst()
      assertEquals("ARCHIVED_FOOTER", cursor.getString(0))
      assertEquals(3, cursor.getInt(1))
    }

    val firstPage = testSubject.load(0, 1, 2, PagedDataSource.CancellationSignal { false }).single()
    assertEquals(Conversation.Type.CHAT_FOLDER_EMPTY, firstPage.type)
    assertEquals(CollieChatFolderSql.ORGANIZED_EMPTY_MARKER, firstPage.threadRecord.unreadCount)
    val context = ApplicationProvider.getApplicationContext<Application>()
    val root = LinearLayout(context)
    val message = TextView(context).apply { id = R.id.folder_empty_message }
    root.addView(message)
    root.addView(View(context).apply { id = R.id.folder_settings })
    val holder = ConversationListAdapter.EmptyFolderViewHolder(root) { }
    holder.bind(firstPage.threadRecord.unreadCount == CollieChatFolderSql.ORGANIZED_EMPTY_MARKER)
    assertEquals(context.getString(R.string.CollieSmartTabs__all_chats_organized), message.text.toString())
    val secondPage = testSubject.load(1, 1, 2, PagedDataSource.CancellationSignal { false }).single()
    assertEquals(Conversation.Type.ARCHIVED_FOOTER, secondPage.type)
    assertEquals(3, secondPage.threadRecord.unreadCount)
  }

  @Test
  fun givenSinglePinnedAndArchivedConversations_whenIGetTotalCount_thenIExpectTwo() {
    // GIVEN
    every { threadTable.getPinnedConversationListCount(ConversationFilter.OFF, allChatsFolder) } returns 1
    every { threadTable.getUnarchivedConversationListCount(ConversationFilter.OFF, allChatsFolder) } returns 1
    every { threadTable.getArchivedConversationListCount(ConversationFilter.OFF) } returns 12

    // WHEN
    val result = testSubject.totalCount

    // THEN
    assertEquals(2, result)
    assertFalse(testSubject.hasConversationFilterFooter())
    assertTrue(testSubject.hasArchivedFooter())
  }

  @Test
  fun givenSingleUnpinnedAndArchivedConversations_whenIGetTotalCount_thenIExpectTwo() {
    // GIVEN
    every { threadTable.getUnarchivedConversationListCount(ConversationFilter.OFF, allChatsFolder) } returns 1
    every { threadTable.getArchivedConversationListCount(ConversationFilter.OFF) } returns 12

    // WHEN
    val result = testSubject.totalCount

    // THEN
    assertEquals(2, result)
    assertFalse(testSubject.hasConversationFilterFooter())
    assertTrue(testSubject.hasArchivedFooter())
  }

  @Test
  fun givenSinglePinnedAndSingleUnpinned_whenIGetTotalCount_thenIExpectTwo() {
    // GIVEN
    every { threadTable.getPinnedConversationListCount(ConversationFilter.OFF, allChatsFolder) } returns 1
    every { threadTable.getUnarchivedConversationListCount(ConversationFilter.OFF, allChatsFolder) } returns 2

    // WHEN
    val result = testSubject.totalCount

    // THEN
    assertEquals(2, result)
    assertFalse(testSubject.hasConversationFilterFooter())
    assertFalse(testSubject.hasArchivedFooter())
  }

  @Test
  fun givenNoConversations_whenIGetCursor_thenIExpectAnEmptyCursor() {
    // GIVEN
    setupThreadDatabaseCursors(0, 0)

    // WHEN
    val cursor = testSubject.getCursor(0, 100)

    // THEN
    verify { threadTable.getUnarchivedConversationList(ConversationFilter.OFF, true, 0, 100, allChatsFolder) }
    verify { threadTable.getUnarchivedConversationList(ConversationFilter.OFF, false, 0, 100, allChatsFolder) }
    assertEquals(0, cursor.count)
  }

  @Test
  fun givenArchivedConversations_whenIGetCursor_thenIExpectOne() {
    // GIVEN
    setupThreadDatabaseCursors(0, 0)
    every { threadTable.getArchivedConversationListCount(ConversationFilter.OFF) } returns 12
    testSubject.totalCount

    // WHEN
    val cursor = testSubject.getCursor(0, 100)

    // THEN
    verify { threadTable.getUnarchivedConversationList(ConversationFilter.OFF, true, 0, 100, allChatsFolder) }
    verify { threadTable.getUnarchivedConversationList(ConversationFilter.OFF, false, 0, 100, allChatsFolder) }
    assertEquals(1, cursor.count)
  }

  @Test
  fun givenSinglePinnedAndArchivedConversations_whenIGetCursor_thenIExpectTwo() {
    // GIVEN
    setupThreadDatabaseCursors(1, 0)
    every { threadTable.getPinnedConversationListCount(ConversationFilter.OFF, allChatsFolder) } returns 1
    every { threadTable.getUnarchivedConversationListCount(ConversationFilter.OFF, allChatsFolder) } returns 1
    every { threadTable.getArchivedConversationListCount(ConversationFilter.OFF) } returns 12
    testSubject.totalCount

    // WHEN
    val cursor = testSubject.getCursor(0, 100)

    // THEN
    verify { threadTable.getUnarchivedConversationList(ConversationFilter.OFF, true, 0, 100, allChatsFolder) }
    verify { threadTable.getUnarchivedConversationList(ConversationFilter.OFF, false, 0, 99, allChatsFolder) }
    assertEquals(2, cursor.count)
  }

  @Test
  fun givenSingleUnpinnedAndArchivedConversations_whenIGetCursor_thenIExpectTwo() {
    // GIVEN
    setupThreadDatabaseCursors(0, 1)
    every { threadTable.getUnarchivedConversationListCount(ConversationFilter.OFF, allChatsFolder) } returns 1
    every { threadTable.getArchivedConversationListCount(ConversationFilter.OFF) } returns 12
    testSubject.totalCount

    // WHEN
    val cursor = testSubject.getCursor(0, 100)

    // THEN
    verify { threadTable.getUnarchivedConversationList(ConversationFilter.OFF, true, 0, 100, allChatsFolder) }
    verify { threadTable.getUnarchivedConversationList(ConversationFilter.OFF, false, 0, 100, allChatsFolder) }
    assertEquals(2, cursor.count)
  }

  @Test
  fun givenSinglePinnedAndSingleUnpinned_whenIGetCursor_thenIExpectTwo() {
    // GIVEN
    setupThreadDatabaseCursors(1, 1)
    every { threadTable.getPinnedConversationListCount(ConversationFilter.OFF, allChatsFolder) } returns 1
    every { threadTable.getUnarchivedConversationListCount(ConversationFilter.OFF, allChatsFolder) } returns 2
    testSubject.totalCount

    // WHEN
    val cursor = testSubject.getCursor(0, 100)

    // THEN
    verify { threadTable.getUnarchivedConversationList(ConversationFilter.OFF, true, 0, 100, allChatsFolder) }
    verify { threadTable.getUnarchivedConversationList(ConversationFilter.OFF, false, 0, 99, allChatsFolder) }
    assertEquals(2, cursor.count)
  }

  @Test
  fun givenLoadingSecondPage_whenIGetCursor_thenIExpectProperOffsetAndCursorCount() {
    // GIVEN
    setupThreadDatabaseCursors(0, 100)
    every { threadTable.getPinnedConversationListCount(ConversationFilter.OFF, allChatsFolder) } returns 4
    every { threadTable.getUnarchivedConversationListCount(ConversationFilter.OFF, allChatsFolder) } returns 104
    testSubject.totalCount

    // WHEN
    val cursor = testSubject.getCursor(50, 100)

    // THEN
    verify { threadTable.getUnarchivedConversationList(ConversationFilter.OFF, true, 50, 100, allChatsFolder) }
    verify { threadTable.getUnarchivedConversationList(ConversationFilter.OFF, false, 46, 100, allChatsFolder) }
    assertEquals(100, cursor.count)
  }

  @Test
  fun givenHasArchivedAndLoadingLastPage_whenIGetCursor_thenIExpectProperOffsetAndCursorCount() {
    // GIVEN
    setupThreadDatabaseCursors(0, 99)
    every { threadTable.getPinnedConversationListCount(ConversationFilter.OFF, allChatsFolder) } returns 4
    every { threadTable.getUnarchivedConversationListCount(ConversationFilter.OFF, allChatsFolder) } returns 103
    every { threadTable.getArchivedConversationListCount(ConversationFilter.OFF) } returns 12
    testSubject.totalCount

    // WHEN
    val cursor = testSubject.getCursor(50, 100)

    // THEN
    verify { threadTable.getUnarchivedConversationList(ConversationFilter.OFF, true, 50, 100, allChatsFolder) }
    verify { threadTable.getUnarchivedConversationList(ConversationFilter.OFF, false, 46, 100, allChatsFolder) }
    assertEquals(100, cursor.count)

    cursor.moveToLast()
    assertEquals(0, cursor.getColumnIndex(ConversationReader.HEADER_COLUMN[0]))
  }

  @Test
  fun givenHasNoArchivedAndIsFiltered_whenIGetCursor_thenIExpectConversationFilterFooter() {
    // GIVEN
    val testSubject = UnarchivedConversationListDataSource(allChatsFolder, ConversationFilter.UNREAD, false)
    setupThreadDatabaseCursors(0, 3)
    every { threadTable.getPinnedConversationListCount(ConversationFilter.UNREAD, allChatsFolder) } returns 0
    every { threadTable.getUnarchivedConversationListCount(ConversationFilter.UNREAD, allChatsFolder) } returns 3
    every { threadTable.getArchivedConversationListCount(ConversationFilter.UNREAD) } returns 0
    testSubject.totalCount

    // WHEN
    val cursor = testSubject.getCursor(0, 5)

    //  THEN
    assertEquals(4, cursor.count)
    assertTrue(testSubject.hasConversationFilterFooter())

    cursor.moveToLast()
    assertEquals(0, cursor.getColumnIndex(ConversationReader.HEADER_COLUMN[0]))
  }

  @Test
  fun givenPinnedFirstDisabled_whenIGetTotalCountAndCursor_thenPinnedSplitAndHeadersAreBypassed() {
    val customFolder = ChatFolderRecord(id = 42, name = "Alpha", folderType = ChatFolderRecord.FolderType.CUSTOM)
    every { RemoteConfig.inlinePinnedChats } returns false
    every { CollieChatFolderSql.isPinnedFirstDisabled(customFolder) } returns true
    every { threadTable.getUnarchivedConversationListCount(ConversationFilter.OFF, customFolder) } returns 12
    setupThreadDatabaseCursors(pinned = 3, unpinned = 5)

    val dataSource = UnarchivedConversationListDataSource(customFolder, ConversationFilter.OFF, false)
    assertEquals(12, dataSource.totalCount)
    assertFalse(dataSource.hasPinnedHeader())
    assertFalse(dataSource.hasUnpinnedHeader())
    assertEquals(0, dataSource.headerOffset)
    verify(exactly = 0) { threadTable.getPinnedConversationListCount(any(), any()) }

    val page1 = dataSource.getCursor(0, 5)
    assertEquals(5, page1.count)
    verify(exactly = 0) { threadTable.getUnarchivedConversationList(any(), true, any(), any(), any()) }
    verify(exactly = 1) { threadTable.getUnarchivedConversationList(ConversationFilter.OFF, false, 0, 5, customFolder) }

    val page2 = dataSource.getCursor(5, 5)
    assertEquals(5, page2.count)
    verify(exactly = 1) { threadTable.getUnarchivedConversationList(ConversationFilter.OFF, false, 5, 5, customFolder) }
  }

  private fun setupThreadDatabaseCursors(pinned: Int, unpinned: Int) {
    every {
      threadTable.getUnarchivedConversationList(any(), true, any(), any(), any())
    } returns mockk<Cursor>(relaxed = true) {
      every { count } returns pinned
    }
    every {
      threadTable.getUnarchivedConversationList(any(), false, any(), any(), any())
    } returns mockk<Cursor>(relaxed = true) {
      every { count } returns unpinned
    }
  }

  private fun setupAllChatsFolder(): ChatFolderRecord {
    return ChatFolderRecord(
      id = 1,
      name = "",
      position = -1,
      includedChats = emptyList(),
      excludedChats = emptyList(),
      showUnread = false,
      showMutedChats = false,
      showIndividualChats = false,
      showGroupChats = false,
      folderType = ChatFolderRecord.FolderType.ALL
    )
  }
}
