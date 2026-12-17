/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import android.app.Application
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import okio.ByteString.Companion.toByteString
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
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.UuidUtil
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.signal.storageservice.storage.protos.groups.Member
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroup
import org.signal.storageservice.storage.protos.groups.local.DecryptedMember
import org.signal.storageservice.storage.protos.groups.local.DecryptedPendingMember
import org.signal.storageservice.storage.protos.groups.local.DecryptedRequestingMember
import org.thoughtcrime.securesms.collie.criteria.ChatType
import org.thoughtcrime.securesms.collie.criteria.CollieCriteriaSpec
import org.thoughtcrime.securesms.collie.criteria.CriteriaCondition
import org.thoughtcrime.securesms.collie.criteria.CriteriaDomain
import org.thoughtcrime.securesms.collie.criteria.CriteriaField
import org.thoughtcrime.securesms.collie.criteria.CriteriaOperator
import org.thoughtcrime.securesms.collie.criteria.CriteriaValue
import org.thoughtcrime.securesms.collie.criteria.MatchGroup
import org.thoughtcrime.securesms.collie.criteria.SortDirection
import org.thoughtcrime.securesms.collie.criteria.SortKey
import org.thoughtcrime.securesms.collie.criteria.SortSpec
import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFolderId
import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFolderRecord
import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFoldersRepository
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieCatchAllConfig
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieCatchAllMode
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieChatFolderEvaluator
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieChatFolderRulesStore
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieGroupSizeRule
import org.thoughtcrime.securesms.conversationlist.CollieChatFolderTabs
import org.thoughtcrime.securesms.conversationlist.model.ConversationFilter
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.profiles.ProfileName
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.storage.StorageSyncHelper
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import org.whispersystems.signalservice.api.storage.SignalChatFolderRecord
import org.whispersystems.signalservice.api.storage.StorageId
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import org.whispersystems.signalservice.internal.storage.protos.ChatFolderRecord as RemoteChatFolderRecord
import org.whispersystems.signalservice.internal.storage.protos.Recipient as RemoteRecipient

/**
 * The shared smart chat tabs acceptance example (also run by Collie Desktop), checked against the folder SQL and the
 * Kotlin evaluator at every step.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class CollieSmartChatTabsTest {

  @get:Rule
  val recipients = RecipientTestRule()

  private lateinit var people: List<RecipientId>

  private lateinit var bookClub: TestGroup
  private lateinit var family: TestGroup
  private lateinit var work: TestGroup
  private lateinit var nightShift: TestGroup
  private lateinit var dana: RecipientId
  private var directThread: Long = 0

  @Before
  fun setUp() {
    mockkObject(CollieFlags)
    every { CollieFlags.smartChatTabs } returns true
    every { CollieFlags.criteriaRuleBuilder } returns true
    people = (1..11).map { recipients.createRecipient("Person $it") }
    dana = recipients.createRecipient("Dana Direct")

    // Six full members including self, two pending and one requesting.
    bookClub = createGroup("Book club", full = people.subList(0, 5), pending = people.subList(5, 7), requesting = people.subList(7, 8))
    family = createGroup("Family", full = people.subList(0, 11))
    work = createGroup("Work", full = people.subList(0, 3))
    nightShift = createGroup("Night shift", full = people.subList(3, 6))
    SignalDatabase.recipients.setMuted(nightShift.recipientId, Long.MAX_VALUE)

    recipients.insertIncomingMessage(dana)
    directThread = SignalDatabase.threads.getThreadIdFor(dana)!!
    SignalDatabase.threads.update(directThread, false)
  }

  @After
  fun tearDown() {
    unmockkObject(CollieFlags)
  }

  @Test
  fun laterOptInPreservesManuallyReorderedAllChats() {
    createFolder(ChatFolderRecord(name = "Small", showGroupChats = true))
    val other = CollieCatchAllConfig(mode = CollieCatchAllMode.UNCATEGORIZED)
    ChatFoldersRepository.saveCatchAll(other)
    assertEquals(ChatFolderRecord.FolderType.ALL, folders().last().folderType)

    ChatFoldersRepository.saveCatchAll(CollieCatchAllConfig())
    val all = allChats()
    ChatFoldersRepository.updatePositions((listOf(all) + folders().filterNot { it.id == all.id }).mapIndexed { index, folder -> folder.copy(position = index) })
    ChatFoldersRepository.saveCatchAll(other)
    assertEquals(ChatFolderRecord.FolderType.ALL, folders().first().folderType)
  }

  @Test
  fun firstOptInWithoutFoldersStillPreservesLaterOrder() {
    val other = CollieCatchAllConfig(mode = CollieCatchAllMode.UNCATEGORIZED)
    ChatFoldersRepository.saveCatchAll(other)
    assertEquals(allChats().id, CollieChatFolderTabs.selectedFolderId(emptyList(), folders(), -1L))
    ChatFoldersRepository.saveCatchAll(CollieCatchAllConfig())
    createFolder(ChatFolderRecord(name = "Small", showGroupChats = true))

    ChatFoldersRepository.saveCatchAll(other)
    assertEquals(ChatFolderRecord.FolderType.ALL, folders().first().folderType)
  }

  @Test
  fun sharedAcceptanceExample() {
    val small = createSmallFromConflictingRecord()
    val unread = createFolder(ChatFolderRecord(name = "Unread", showUnread = true, showIndividualChats = true, showGroupChats = true, showMutedChats = true))

    // The device starts in All chats.
    assertEquals(setOf(bookClub.threadId, family.threadId, work.threadId, nightShift.threadId, directThread), sqlThreads(allChats()))

    ChatFoldersRepository.saveCatchAll(CollieCatchAllConfig(mode = CollieCatchAllMode.UNCATEGORIZED))
    assertEquals("Other moves after the person's tabs", ChatFolderRecord.FolderType.ALL, folders().last().folderType)
    assertEquals(ChatFolderRecord.FolderType.ALL, SignalDatabase.chatFolders.getCurrentChatFolders().last().folderType)

    assertTabs(small(), setOf(bookClub.threadId, family.threadId))
    assertTabs(allChats(), setOf(work.threadId, nightShift.threadId, directThread))
    assertTabs(unread(), setOf(directThread))
    assertTrue(SignalDatabase.threads.getUnreadCountByChatFolder(allChats()) > 0)

    // Read the direct chat: it leaves Unread, stays in Other, and Other's badge clears.
    SignalDatabase.threads.setRead(directThread)
    assertTabs(unread(), emptySet())
    assertTabs(allChats(), setOf(work.threadId, nightShift.threadId, directThread))
    assertEquals(0, SignalDatabase.threads.getUnreadCountByChatFolder(allChats()))

    // Promote a pending Book club member: seven full members leave Small for Other.
    bookClub.update(full = people.subList(0, 6), pending = people.subList(6, 7), requesting = people.subList(7, 8))
    assertEquals(7, activeMembers(bookClub))
    assertTabs(small(), setOf(family.threadId))
    assertTabs(allChats(), setOf(bookClub.threadId, work.threadId, nightShift.threadId, directThread))

    // Explicitly include Book club and it returns to Small.
    SignalDatabase.chatFolders.addToFolder(small().id, listOf(bookClub.threadId))
    assertTabs(small(), setOf(bookClub.threadId, family.threadId))
    assertTabs(allChats(), setOf(work.threadId, nightShift.threadId, directThread))

    // Archive the rest: Other hides and a selected Other falls back to the first visible tab.
    SignalDatabase.threads.setArchived(setOf(work.threadId, nightShift.threadId, directThread), true)
    assertTabs(allChats(), emptySet())
    val catchAll = CollieChatFolderRulesStore.catchAll()
    val visible = CollieChatFolderTabs.visibleFolders(folders(), catchAll)
    assertEquals(listOf("Small", "Unread"), visible.map { it.name })
    assertEquals(small().id, CollieChatFolderTabs.selectedFolderId(visible, folders(), allChats().id))
    assertTrue("Settings still list the catch-all folder", folders().any { it.folderType == ChatFolderRecord.FolderType.ALL })

    // A new uncategorized unread chat brings Other back in its chosen position with a badge.
    val eve = recipients.createRecipient("Eve New")
    recipients.insertIncomingMessage(eve)
    val eveThread = SignalDatabase.threads.getThreadIdFor(eve)!!
    SignalDatabase.threads.update(eveThread, false)
    assertTabs(allChats(), setOf(eveThread))
    val reappeared = CollieChatFolderTabs.visibleFolders(folders(), catchAll)
    assertEquals(listOf(ChatFolderRecord.FolderType.CUSTOM, ChatFolderRecord.FolderType.CUSTOM, ChatFolderRecord.FolderType.ALL), reappeared.map { it.folderType })
    assertTrue(SignalDatabase.threads.getUnreadCountByChatFolder(allChats()) > 0)
    assertEquals(allChats().id, CollieChatFolderTabs.selectedFolderId(reappeared, folders(), allChats().id))
  }

  @Test
  fun unavailableMembershipFailsClosedUnlessIncluded() {
    val small = createFolder(ChatFolderRecord(name = "Small", showGroupChats = true, groupSizeRule = CollieGroupSizeRule(maxMembers = 6)))
    val large = createFolder(ChatFolderRecord(name = "Large", showGroupChats = true, groupSizeRule = CollieGroupSizeRule(minMembers = 2)))
    CollieChatFolderRulesStore.setCatchAll(CollieCatchAllConfig(mode = CollieCatchAllMode.UNCATEGORIZED))

    // Membership unknown: no rows in group_membership for Work.
    (listOf(recipients.self) + people.subList(0, 3)).forEach { SignalDatabase.groups.remove(work.groupId, it) }
    assertEquals(0, activeMembers(work))

    assertFalse(work.threadId in sqlThreads(small()))
    assertFalse(work.threadId in sqlThreads(large()))
    assertTrue(work.threadId in sqlThreads(allChats()))
    assertParity(small())
    assertParity(allChats())

    SignalDatabase.chatFolders.addToFolder(small().id, listOf(work.threadId))
    assertTabs(small(), setOf(work.threadId, bookClub.threadId, nightShift.threadId))
    assertFalse(work.threadId in sqlThreads(allChats()))
  }

  @Test
  fun sizeBoundsAreInclusiveInSql() {
    createFolder(ChatFolderRecord(name = "Exactly six", showGroupChats = true, groupSizeRule = CollieGroupSizeRule(minMembers = 6, maxMembers = 6)))
    createFolder(ChatFolderRecord(name = "Large", showGroupChats = true, groupSizeRule = CollieGroupSizeRule(minMembers = 7)))

    assertTabs(folder("Exactly six"), setOf(bookClub.threadId))
    assertTabs(folder("Large"), setOf(family.threadId))
  }

  @Test
  fun stockBehaviorWithoutCollieRules() {
    val groups = createFolder(ChatFolderRecord(name = "Groups", showGroupChats = true))

    assertEquals(CollieCatchAllConfig(), CollieChatFolderRulesStore.catchAll())
    assertEquals(sqlThreads(allChats()), allThreads())
    assertEquals(SignalDatabase.threads.getUnarchivedConversationListCount(ConversationFilter.OFF), SignalDatabase.threads.getUnarchivedConversationListCount(ConversationFilter.OFF, allChats()))
    assertEquals(CollieChatFolderSql.groupChatsCondition(null), "${RecipientTable.TABLE_NAME}.${RecipientTable.TYPE} = ${RecipientTable.RecipientType.GV2.id}")
    assertTabs(groups(), setOf(bookClub.threadId, family.threadId, work.threadId, nightShift.threadId))
    assertEquals(folders(), CollieChatFolderTabs.visibleFolders(folders(), CollieChatFolderRulesStore.catchAll()))
  }

  @Test
  fun visibleEmptyOtherStaysWhenNotHiding() {
    createFolder(ChatFolderRecord(name = "Everything", showIndividualChats = true, showGroupChats = true))
    CollieChatFolderRulesStore.setCatchAll(CollieCatchAllConfig(mode = CollieCatchAllMode.UNCATEGORIZED, hideWhenEmpty = false))

    assertTabs(allChats(), emptySet())
    assertEquals(folders(), CollieChatFolderTabs.visibleFolders(folders(), CollieChatFolderRulesStore.catchAll()))
  }

  @Test
  fun criteriaPersistenceStripsExceptionsAndDecodesLegacyOverlays() {
    val folderId = ChatFolderId.generate()
    val rawSpec = CollieCriteriaSpec(
      domain = CriteriaDomain.CHAT,
      matchGroups = listOf(MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TITLE, CriteriaOperator.CONTAINS, CriteriaValue.Text("Book"))))),
      alwaysIncludeIds = listOf("10"),
      alwaysExcludeIds = listOf("20"),
      sort = SortSpec(SortKey.ALPHABETICAL.wire, SortDirection.ASC, pinnedFirst = true)
    )
    CollieChatFolderRulesStore.setFolderRules(folderId, CollieGroupSizeRule(maxMembers = 6), rawSpec)

    val loaded = CollieChatFolderRulesStore.criteria(folderId)
    assertEquals(rawSpec.copy(alwaysIncludeIds = emptyList(), alwaysExcludeIds = emptyList()), loaded)
    assertEquals(CollieGroupSizeRule(maxMembers = 6), CollieChatFolderRulesStore.groupSizeRule(folderId))

    // Legacy overlay JSON without a "criteria" key still decodes cleanly.
    val legacyJson = """{"catchAll":{"mode":"all","customName":"","hideWhenEmpty":true},"hasUsedUncategorized":false,"folders":{"$folderId":{"groupSizeRule":{"maxMembers":6}}}}"""
    recipients.signalStore.collieChatFolders.overlayJson = legacyJson
    assertEquals(CollieGroupSizeRule(maxMembers = 6), CollieChatFolderRulesStore.groupSizeRule(folderId))
    assertEquals(null, CollieChatFolderRulesStore.criteria(folderId))
  }

  @Test
  fun advancedCriteriaFiltersRuntimeThreadsCatchAllAndSortOrder() {
    val bookSpec = CollieCriteriaSpec(
      domain = CriteriaDomain.CHAT,
      matchGroups = listOf(
        MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TITLE, CriteriaOperator.CONTAINS, CriteriaValue.Text("Book"))))
      )
    )
    val books = createFolder(ChatFolderRecord(name = "Books", showMutedChats = false, criteria = bookSpec))

    val unreadOnlySpec = CollieCriteriaSpec(
      domain = CriteriaDomain.CHAT,
      matchGroups = listOf(
        MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_IS_UNREAD, CriteriaOperator.IS_TRUE)))
      )
    )
    val unreadCriteria = createFolder(ChatFolderRecord(name = "Unread Criteria", criteria = unreadOnlySpec))

    val sortedGroupsSpec = CollieCriteriaSpec(
      domain = CriteriaDomain.CHAT,
      matchGroups = listOf(
        MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TYPE, CriteriaOperator.IS, CriteriaValue.Text(ChatType.GROUP))))
      ),
      sort = SortSpec(SortKey.ALPHABETICAL.wire, SortDirection.ASC, pinnedFirst = true)
    )
    val sortedGroups = createFolder(ChatFolderRecord(name = "Alpha Groups", showMutedChats = true, criteria = sortedGroupsSpec))

    ChatFoldersRepository.saveCatchAll(CollieCatchAllConfig(mode = CollieCatchAllMode.UNCATEGORIZED))

    assertTabs(books(), setOf(bookClub.threadId))
    assertTabs(unreadCriteria(), setOf(directThread))
    assertTabs(sortedGroups(), setOf(bookClub.threadId, family.threadId, work.threadId, nightShift.threadId))
    // Unread-only criteria folder does NOT categorize directThread, so directThread stays in Other!
    assertTabs(allChats(), setOf(directThread))

    // Explicit include / exclude still apply on top of saved criteria.
    SignalDatabase.chatFolders.addToFolder(books().id, listOf(directThread))
    SignalDatabase.chatFolders.removeFromFolder(books().id, bookClub.threadId)
    assertTabs(books(), setOf(directThread))

    // Criteria sort (ALPHABETICAL ASC) orders getUnarchivedConversationList.
    val orderedAlpha = SignalDatabase.threads.getUnarchivedConversationList(ConversationFilter.OFF, pinned = false, offset = 0, limit = 20, chatFolder = sortedGroups()).use { cursor ->
      val ids = mutableListOf<Long>()
      while (cursor.moveToNext()) {
        ids += cursor.getLong(cursor.getColumnIndexOrThrow(ThreadTable.ID))
      }
      ids
    }
    assertEquals(listOf(bookClub.threadId, family.threadId, nightShift.threadId, work.threadId), orderedAlpha)

    // Criteria sort (GROUP_SIZE DESC): Family (12) > Book club (6) > Work (4) / Night shift (4).
    val sizeSorted = sortedGroups().copy(criteria = sortedGroupsSpec.copy(sort = SortSpec(SortKey.GROUP_SIZE.wire, SortDirection.DESC, pinnedFirst = true)))
    val orderedSize = SignalDatabase.threads.getUnarchivedConversationList(ConversationFilter.OFF, pinned = false, offset = 0, limit = 20, chatFolder = sizeSorted).use { cursor ->
      val ids = mutableListOf<Long>()
      while (cursor.moveToNext()) {
        ids += cursor.getLong(cursor.getColumnIndexOrThrow(ThreadTable.ID))
      }
      ids
    }
    assertEquals(family.threadId, orderedSize[0])
    assertEquals(bookClub.threadId, orderedSize[1])

    // Pin Work: with pinnedFirst = true it stays in the pinned split; with pinnedFirst = false it sorts inline alphabetically at the end.
    SignalDatabase.threads.pinConversations(listOf(work.threadId))
    assertEquals(1, SignalDatabase.threads.getPinnedConversationListCount(ConversationFilter.OFF, sortedGroups()))
    val pinnedFirstUnpinned = SignalDatabase.threads.getUnarchivedConversationList(ConversationFilter.OFF, pinned = false, offset = 0, limit = 20, chatFolder = sortedGroups()).use { cursor ->
      val ids = mutableListOf<Long>()
      while (cursor.moveToNext()) {
        ids += cursor.getLong(cursor.getColumnIndexOrThrow(ThreadTable.ID))
      }
      ids
    }
    assertEquals(listOf(bookClub.threadId, family.threadId, nightShift.threadId), pinnedFirstUnpinned)

    val mixedAlpha = sortedGroups().copy(criteria = sortedGroupsSpec.copy(sort = SortSpec(SortKey.ALPHABETICAL.wire, SortDirection.ASC, pinnedFirst = false)))
    assertEquals(0, SignalDatabase.threads.getPinnedConversationListCount(ConversationFilter.OFF, mixedAlpha))
    assertEquals(4, SignalDatabase.threads.getUnarchivedConversationListCount(ConversationFilter.OFF, mixedAlpha))
    val pinnedSplitWhenDisabled = SignalDatabase.threads.getUnarchivedConversationList(ConversationFilter.OFF, pinned = true, offset = 0, limit = 20, chatFolder = mixedAlpha).use { it.count }
    assertEquals(0, pinnedSplitWhenDisabled)
    val orderedMixed = SignalDatabase.threads.getUnarchivedConversationList(ConversationFilter.OFF, pinned = false, offset = 0, limit = 20, chatFolder = mixedAlpha).use { cursor ->
      val ids = mutableListOf<Long>()
      while (cursor.moveToNext()) {
        ids += cursor.getLong(cursor.getColumnIndexOrThrow(ThreadTable.ID))
      }
      ids
    }
    assertEquals(listOf(bookClub.threadId, family.threadId, nightShift.threadId, work.threadId), orderedMixed)
  }

  @Test
  fun loadChatFactsPopulatesNoteToSelfTitleForSelfThread() {
    recipients.insertOutgoingMessage(recipients.self)
    val selfThread = SignalDatabase.threads.getThreadIdFor(recipients.self)!!
    SignalDatabase.threads.update(selfThread, false)

    val selfFacts = CollieChatFolderSql.loadChatFacts().single { it.threadId == selfThread }
    assertTrue(selfFacts.isSelf)
    assertEquals("Note to Self", selfFacts.title)

    val noteSpec = CollieCriteriaSpec(
      domain = CriteriaDomain.CHAT,
      matchGroups = listOf(
        MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TITLE, CriteriaOperator.CONTAINS, CriteriaValue.Text("Note to Self"))))
      )
    )
    val notesFolder = createFolder(ChatFolderRecord(name = "Notes", criteria = noteSpec))
    assertTabs(notesFolder(), setOf(selfThread))
  }

  @Test
  fun alphabeticalSortOrdersSelfChatByNoteToSelfInsteadOfProfileName() {
    SignalDatabase.recipients.setProfileName(recipients.self, ProfileName.fromParts("Aaron", ""))
    recipients.insertOutgoingMessage(recipients.self)
    val selfThread = SignalDatabase.threads.getThreadIdFor(recipients.self)!!
    SignalDatabase.threads.update(selfThread, false)

    val bob = recipients.createRecipient("Bob")
    recipients.insertIncomingMessage(bob)
    val bobThread = SignalDatabase.threads.getThreadIdFor(bob)!!
    SignalDatabase.threads.update(bobThread, false)

    val zara = recipients.createRecipient("Zara")
    recipients.insertIncomingMessage(zara)
    val zaraThread = SignalDatabase.threads.getThreadIdFor(zara)!!
    SignalDatabase.threads.update(zaraThread, false)

    val alphaAscSpec = CollieCriteriaSpec(
      domain = CriteriaDomain.CHAT,
      matchGroups = listOf(
        MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TYPE, CriteriaOperator.IS_ANY_OF, CriteriaValue.TextList(listOf(ChatType.DIRECT, ChatType.NOTE_TO_SELF)))))
      ),
      sort = SortSpec(SortKey.ALPHABETICAL.wire, SortDirection.ASC, pinnedFirst = false)
    )
    val alphaAscFolder = createFolder(ChatFolderRecord(name = "Alpha Asc", criteria = alphaAscSpec))

    val ascOrder = SignalDatabase.threads.getUnarchivedConversationList(ConversationFilter.OFF, pinned = false, offset = 0, limit = 20, chatFolder = alphaAscFolder()).use { cursor ->
      val ids = mutableListOf<Long>()
      while (cursor.moveToNext()) {
        ids += cursor.getLong(cursor.getColumnIndexOrThrow(ThreadTable.ID))
      }
      ids
    }
    // Bob < Dana Direct < Note to Self (not Aaron) < Zara
    assertEquals(listOf(bobThread, directThread, selfThread, zaraThread), ascOrder)

    val alphaDescFolder = alphaAscFolder().copy(
      criteria = alphaAscSpec.copy(sort = SortSpec(SortKey.ALPHABETICAL.wire, SortDirection.DESC, pinnedFirst = false))
    )
    val descOrder = SignalDatabase.threads.getUnarchivedConversationList(ConversationFilter.OFF, pinned = false, offset = 0, limit = 20, chatFolder = alphaDescFolder).use { cursor ->
      val ids = mutableListOf<Long>()
      while (cursor.moveToNext()) {
        ids += cursor.getLong(cursor.getColumnIndexOrThrow(ThreadTable.ID))
      }
      ids
    }
    assertEquals(listOf(zaraThread, selfThread, directThread, bobThread), descOrder)
  }

  @Test
  fun recipientNicknameChangeNotifiesConversationListWhenCriteriaFolderExists() {
    val realObserver = DatabaseObserver()
    val previousObserver = AppDependencies.databaseObserver
    every { AppDependencies.databaseObserver } returns realObserver
    val notifications = AtomicInteger(0)
    val observer = DatabaseObserver.Observer { notifications.incrementAndGet() }
    realObserver.registerConversationListObserver(observer)
    try {
      realObserver.flush()
      notifications.set(0)

      // Without any criteria folder, nickname updates do not notify conversation-list observers.
      SignalDatabase.recipients.setNicknameAndNote(dana, ProfileName.fromParts("Plain", ""), "")
      realObserver.flush()
      assertEquals(0, notifications.get())

      // With a title-rule criteria folder, nickname updates notify conversation-list observers and update folder membership.
      val projectSpec = CollieCriteriaSpec(
        domain = CriteriaDomain.CHAT,
        matchGroups = listOf(
          MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TITLE, CriteriaOperator.CONTAINS, CriteriaValue.Text("ProjectX"))))
        )
      )
      val projectFolder = createFolder(ChatFolderRecord(name = "ProjectX", criteria = projectSpec))
      realObserver.flush()
      assertTabs(projectFolder(), emptySet())

      notifications.set(0)
      SignalDatabase.recipients.setNicknameAndNote(dana, ProfileName.fromParts("ProjectX Lead", ""), "")
      realObserver.flush()
      assertTrue("Expected conversation list observer notification after nickname change", notifications.get() > 0)
      assertTabs(projectFolder(), setOf(directThread))
    } finally {
      realObserver.unregisterObserver(observer)
      every { AppDependencies.databaseObserver } returns previousObserver
    }
  }

  // region Helpers

  private fun createSmallFromConflictingRecord(): () -> ChatFolderRecord {
    val folderId = ChatFolderId.generate()
    val proto = RemoteChatFolderRecord.Builder().apply {
      identifier = UuidUtil.toByteArray(folderId.uuid).toByteString()
      name = "Small"
      position = 1
      showOnlyUnread = false
      showMutedChats = false
      includeAllIndividualChats = false
      includeAllGroupChats = true
      folderType = RemoteChatFolderRecord.FolderType.CUSTOM
      includedRecipients = listOf(family.remote(), work.remote())
      excludedRecipients = listOf(work.remote())
    }.build()
    SignalDatabase.chatFolders.insertChatFolderFromStorageSync(SignalChatFolderRecord(StorageId.forChatFolder(StorageSyncHelper.generateKey()), proto))
    CollieChatFolderRulesStore.setGroupSizeRule(folderId, CollieGroupSizeRule(maxMembers = 6))
    return { folder("Small") }
  }

  private fun createFolder(record: ChatFolderRecord): () -> ChatFolderRecord {
    ChatFoldersRepository.createFolder(record, emptySet(), emptySet())
    return { folder(record.name) }
  }

  private fun folders(): List<ChatFolderRecord> = SignalDatabase.chatFolders.getCurrentChatFolders()

  private fun folder(name: String): ChatFolderRecord = folders().single { it.name == name && it.folderType != ChatFolderRecord.FolderType.ALL }

  private fun allChats(): ChatFolderRecord = folders().single { it.folderType == ChatFolderRecord.FolderType.ALL }

  private fun sqlThreads(folder: ChatFolderRecord): Set<Long> = SignalDatabase.threads.getThreadIdsByChatFolder(folder).toSet()

  private fun allThreads(): Set<Long> = CollieChatFolderSql.loadChatFacts().map { it.threadId }.toSet()

  private fun kotlinThreads(folder: ChatFolderRecord): Set<Long> {
    val facts = CollieChatFolderSql.loadChatFacts()
    val allFolders = folders()
    return if (folder.folderType == ChatFolderRecord.FolderType.ALL) {
      facts.filter { CollieChatFolderEvaluator.matchesCatchAll(it, allFolders, CollieChatFolderRulesStore.catchAll()) }
    } else {
      facts.filter { CollieChatFolderEvaluator.matches(folder, it, allFolders) }
    }.map { it.threadId }.toSet()
  }

  private fun assertParity(folder: ChatFolderRecord) {
    assertEquals("SQL and Kotlin disagree for ${folder.name.ifEmpty { "catch-all" }}", sqlThreads(folder), kotlinThreads(folder))
  }

  private fun assertTabs(folder: ChatFolderRecord, expected: Set<Long>) {
    assertEquals(expected, sqlThreads(folder))
    assertParity(folder)
    assertEquals(expected.size, SignalDatabase.threads.getUnarchivedConversationListCount(ConversationFilter.OFF, folder))
  }

  private fun activeMembers(group: TestGroup): Int = CollieChatFolderSql.loadChatFacts().single { it.threadId == group.threadId }.activeMemberCount

  private fun createGroup(title: String, full: List<RecipientId>, pending: List<RecipientId> = emptyList(), requesting: List<RecipientId> = emptyList()): TestGroup {
    val masterKey = GroupMasterKey(Random.nextBytes(GroupMasterKey.SIZE))
    val groupId = SignalDatabase.groups.create(masterKey, decryptedGroup(title, 0, full, pending, requesting), null)!!
    val recipientId = SignalDatabase.recipients.getOrInsertFromGroupId(groupId)
    SignalDatabase.recipients.setProfileSharing(recipientId, true)
    recipients.insertOutgoingMessage(recipientId)
    val threadId = SignalDatabase.threads.getThreadIdFor(recipientId)!!
    SignalDatabase.threads.update(threadId, false)
    return TestGroup(title, masterKey, groupId, recipientId, threadId)
  }

  private fun decryptedGroup(title: String, revision: Int, full: List<RecipientId>, pending: List<RecipientId>, requesting: List<RecipientId>): DecryptedGroup {
    val selfMember = DecryptedMember(aciBytes = recipients.selfAci.toByteString(), role = Member.Role.ADMINISTRATOR)
    return DecryptedGroup.Builder()
      .title(title)
      .revision(revision)
      .members(listOf(selfMember) + full.map { DecryptedMember(aciBytes = Recipient.resolved(it).requireAci().toByteString(), role = Member.Role.DEFAULT) })
      .pendingMembers(pending.map { DecryptedPendingMember(serviceIdBytes = Recipient.resolved(it).requireAci().toByteString(), role = Member.Role.DEFAULT) })
      .requestingMembers(requesting.map { DecryptedRequestingMember(aciBytes = Recipient.resolved(it).requireAci().toByteString()) })
      .build()
  }

  private inner class TestGroup(
    val title: String,
    val masterKey: GroupMasterKey,
    val groupId: GroupId.V2,
    val recipientId: RecipientId,
    val threadId: Long
  ) {
    private var revision = 0

    fun update(full: List<RecipientId>, pending: List<RecipientId>, requesting: List<RecipientId>) {
      revision++
      SignalDatabase.groups.update(masterKey, decryptedGroup(title, revision, full, pending, requesting), null)
    }

    fun remote(): RemoteRecipient = RemoteRecipient(groupMasterKey = masterKey.serialize().toByteString())
  }

  // endregion
}
