/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.storage

import android.app.Application
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import okio.Buffer
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.util.UuidUtil
import org.thoughtcrime.securesms.collie.criteria.ChatType
import org.thoughtcrime.securesms.collie.criteria.CollieCriteriaSpec
import org.thoughtcrime.securesms.collie.criteria.CriteriaCondition
import org.thoughtcrime.securesms.collie.criteria.CriteriaDomain
import org.thoughtcrime.securesms.collie.criteria.CriteriaField
import org.thoughtcrime.securesms.collie.criteria.CriteriaOperator
import org.thoughtcrime.securesms.collie.criteria.CriteriaValue
import org.thoughtcrime.securesms.collie.criteria.MatchGroup
import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFolderId
import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFolderRecord
import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFoldersRepository
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieCatchAllConfig
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieCatchAllMode
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieChatFolderRulesStore
import org.thoughtcrime.securesms.components.settings.app.chats.folders.CollieGroupSizeRule
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import org.whispersystems.signalservice.api.storage.SignalChatFolderRecord
import org.whispersystems.signalservice.api.storage.StorageId
import org.whispersystems.signalservice.internal.storage.protos.ChatFolderRecord as RemoteChatFolderRecord

/**
 * Smart chat tab rules stay on this device: Storage Service records, unknown fields and the built-in folder are the
 * same with or without them, and rules for deleted folders are forgotten.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class CollieChatFolderStorageSyncTest {

  @get:Rule
  val recipients = RecipientTestRule()

  @Before
  fun setUp() {
    mockkObject(CollieFlags)
    every { CollieFlags.smartChatTabs } returns true
    every { CollieFlags.criteriaRuleBuilder } returns true
  }

  @After
  fun tearDown() {
    unmockkObject(CollieFlags)
  }

  /** A field number Signal's ChatFolderRecord doesn't define, as a newer client would write it. */
  private val unknownFields: ByteArray = Buffer().apply {
    writeByte((99 shl 3) and 0x7F or 0x80)
    writeByte(99 shr 4)
    writeByte(1)
  }.readByteArray()

  @Test
  fun groupSizeRuleNeverReachesStorageService() {
    val folder = ChatFolderRecord(
      id = 7,
      name = "Small",
      position = 1,
      showGroupChats = true,
      showMutedChats = false,
      storageServiceProto = unknownFields
    )
    val rawStorageId = StorageSyncHelper.generateKey()

    val stock = StorageSyncModels.localToRemoteChatFolder(folder, rawStorageId)
    val withRule = StorageSyncModels.localToRemoteChatFolder(folder.copy(groupSizeRule = CollieGroupSizeRule(maxMembers = 6)), rawStorageId)

    assertArrayEquals(stock.proto.encode(), withRule.proto.encode())
    assertTrue("groups stay on for stock clients", withRule.proto.includeAllGroupChats)
    assertEquals(unknownFields.toByteString(), withRule.proto.unknownFields)
    assertArrayEquals(stock.serializedUnknowns, withRule.serializedUnknowns)
  }

  @Test
  fun recordWithoutUnknownsEmitsOnlyStandardFields() {
    val folder = ChatFolderRecord(id = 7, name = "Large", position = 1, showGroupChats = true, groupSizeRule = CollieGroupSizeRule(minMembers = 7))

    val remote = StorageSyncModels.localToRemoteChatFolder(folder, StorageSyncHelper.generateKey())

    assertEquals(0, remote.proto.unknownFields.size)
    assertNull(remote.serializedUnknowns)
  }

  @Test
  fun builtInFolderKeepsItsIdentityWhenItBecomesOther() {
    ChatFoldersRepository.createFolder(ChatFolderRecord(name = "Groups", showGroupChats = true), emptySet(), emptySet())
    val before = allChats()

    ChatFoldersRepository.saveCatchAll(CollieCatchAllConfig(mode = CollieCatchAllMode.UNCATEGORIZED, customName = "Later", hideWhenEmpty = true))
    val after = allChats()

    assertEquals(before.chatFolderId, after.chatFolderId)
    assertEquals(ChatFolderRecord.FolderType.ALL, after.folderType)
    assertEquals(before.copy(position = after.position, storageServiceId = after.storageServiceId), after)
    assertTrue(after.showIndividualChats && after.showGroupChats && after.showMutedChats && !after.showUnread)

    val remote = StorageSyncModels.localToRemoteChatFolder(after, after.storageServiceId!!.raw)
    assertEquals(RemoteChatFolderRecord.FolderType.ALL, remote.proto.folderType)
    assertEquals("", remote.proto.name)
    assertEquals(UuidUtil.toByteArray(before.chatFolderId.uuid).toByteString(), remote.proto.identifier)
  }

  @Test
  fun rulesAreNotBackedUp() {
    assertEquals(emptyList<String>(), recipients.signalStore.collieChatFolders.keysToIncludeInBackup)
  }

  @Test
  fun deletingAFolderForgetsItsRule() {
    val id = createRuledFolder("Small")

    SignalDatabase.chatFolders.deleteChatFolder(folder("Small"))

    assertNull(CollieChatFolderRulesStore.groupSizeRule(id))
  }

  @Test
  fun storageServiceTombstoneForgetsTheRule() {
    val id = createRuledFolder("Small")
    val local = folder("Small")

    SignalDatabase.chatFolders.updateChatFolderFromStorageSync(remoteRecord(id, local, deletedAt = System.currentTimeMillis()))

    assertNull(CollieChatFolderRulesStore.groupSizeRule(id))
  }

  @Test
  fun remoteRenameKeepsTheRuleAndRemoteGroupsOffDropsIt() {
    val id = createRuledFolder("Small")
    val local = folder("Small")

    SignalDatabase.chatFolders.updateChatFolderFromStorageSync(remoteRecord(id, local, name = "Tiny"))
    assertEquals(CollieGroupSizeRule(maxMembers = 6), CollieChatFolderRulesStore.groupSizeRule(id))
    assertEquals(CollieGroupSizeRule(maxMembers = 6), folder("Tiny").groupSizeRule)

    SignalDatabase.chatFolders.updateChatFolderFromStorageSync(remoteRecord(id, local, name = "Tiny", includeGroups = false))
    assertNull(CollieChatFolderRulesStore.groupSizeRule(id))
  }

  @Test
  fun matchingRecordForMergeCarriesNoRule() {
    val id = createRuledFolder("Small")
    val processor = ChatFolderRecordProcessor()
    val local = folder("Small")

    val matching = processor.getMatching(remoteRecord(id, local), StorageKeyGenerator { StorageSyncHelper.generateKey() })

    assertTrue(matching.isPresent)
    assertArrayEquals(StorageSyncModels.localToRemoteChatFolder(local.copy(groupSizeRule = null), local.storageServiceId!!.raw).proto.encode(), matching.get().proto.encode())
  }

  @Test
  fun criteriaNeverReachesStorageServiceAndTombstoneForgetsIt() {
    val criteria = CollieCriteriaSpec(
      domain = CriteriaDomain.CHAT,
      matchGroups = listOf(MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TYPE, CriteriaOperator.IS, CriteriaValue.Text(ChatType.GROUP)))))
    )
    val base = ChatFolderRecord(id = 9, name = "Advanced", position = 1, showGroupChats = true, storageServiceProto = unknownFields)
    val rawStorageId = StorageSyncHelper.generateKey()

    val stock = StorageSyncModels.localToRemoteChatFolder(base, rawStorageId)
    val withCriteria = StorageSyncModels.localToRemoteChatFolder(base.copy(criteria = criteria), rawStorageId)
    assertArrayEquals(stock.proto.encode(), withCriteria.proto.encode())
    assertArrayEquals(stock.serializedUnknowns, withCriteria.serializedUnknowns)

    ChatFoldersRepository.createFolder(ChatFolderRecord(name = "Advanced", showGroupChats = true, groupSizeRule = CollieGroupSizeRule(maxMembers = 6), criteria = criteria), emptySet(), emptySet())
    val stored = folder("Advanced")
    assertEquals(criteria, stored.criteria)

    // Remote groups-off drops groupSizeRule but preserves independent device-local criteria.
    SignalDatabase.chatFolders.updateChatFolderFromStorageSync(remoteRecord(stored.chatFolderId, stored, includeGroups = false))
    assertNull(CollieChatFolderRulesStore.groupSizeRule(stored.chatFolderId))
    assertEquals(criteria, CollieChatFolderRulesStore.criteria(stored.chatFolderId))

    // Storage Service tombstone forgets both groupSizeRule and criteria.
    SignalDatabase.chatFolders.updateChatFolderFromStorageSync(remoteRecord(stored.chatFolderId, stored, deletedAt = System.currentTimeMillis()))
    assertNull(CollieChatFolderRulesStore.criteria(stored.chatFolderId))
  }

  private fun createRuledFolder(name: String): ChatFolderId {
    ChatFoldersRepository.createFolder(ChatFolderRecord(name = name, showGroupChats = true, groupSizeRule = CollieGroupSizeRule(maxMembers = 6)), emptySet(), emptySet())
    val id = folder(name).chatFolderId
    assertNotNull(CollieChatFolderRulesStore.groupSizeRule(id))
    return id
  }

  private fun remoteRecord(id: ChatFolderId, local: ChatFolderRecord, name: String = local.name, includeGroups: Boolean = true, deletedAt: Long = 0): SignalChatFolderRecord {
    val proto = RemoteChatFolderRecord.Builder().apply {
      identifier = UuidUtil.toByteArray(id.uuid).toByteString()
      this.name = name
      position = if (deletedAt > 0) -1 else local.position
      showOnlyUnread = false
      showMutedChats = true
      includeAllIndividualChats = false
      includeAllGroupChats = includeGroups
      folderType = RemoteChatFolderRecord.FolderType.CUSTOM
      deletedAtTimestampMs = deletedAt
    }.build()
    return SignalChatFolderRecord(StorageId.forChatFolder(StorageSyncHelper.generateKey()), proto)
  }

  private fun folder(name: String): ChatFolderRecord = SignalDatabase.chatFolders.getCurrentChatFolders().single { it.name == name }

  private fun allChats(): ChatFolderRecord = SignalDatabase.chatFolders.getCurrentChatFolders().single { it.folderType == ChatFolderRecord.FolderType.ALL }
}
