/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.chats.folders

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.keyvalue.SignalStore

/**
 * The device-local overlay for smart chat tabs: a group-size rule per folder, keyed by the folder's synced
 * [ChatFolderId], and the catch-all tab settings. Writes refresh the folder tabs and the conversation list.
 */
object CollieChatFolderRulesStore {

  private val TAG = Log.tag(CollieChatFolderRulesStore::class)

  private val json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
  }

  @Serializable
  data class FolderRules(val groupSizeRule: CollieGroupSizeRule? = null)

  @Serializable
  data class Overlay(
    val catchAll: CollieCatchAllConfig = CollieCatchAllConfig(),
    val hasUsedUncategorized: Boolean = false,
    val folders: Map<String, FolderRules> = emptyMap()
  )

  private var cachedJson: String? = null
  private var cachedOverlay: Overlay = Overlay()

  @Synchronized
  fun overlay(): Overlay {
    val raw = SignalStore.collieChatFolders.overlayJson
    if (raw == cachedJson) {
      return cachedOverlay
    }

    val parsed = if (raw == null) {
      Overlay()
    } else {
      try {
        json.decodeFromString(Overlay.serializer(), raw)
      } catch (e: IllegalArgumentException) {
        Log.w(TAG, "Unreadable chat folder rules, using stock behavior", e)
        Overlay()
      }
    }
    cachedJson = raw
    cachedOverlay = parsed
    return parsed
  }

  fun catchAll(): CollieCatchAllConfig = overlay().catchAll

  fun groupSizeRule(chatFolderId: ChatFolderId): CollieGroupSizeRule? = overlay().folders[chatFolderId.toString()]?.groupSizeRule

  fun setCatchAll(config: CollieCatchAllConfig) {
    val sanitized = config.copy(customName = CollieCatchAllConfig.capCatchAllName(config.customName.trim()))
    update { it.copy(catchAll = sanitized, hasUsedUncategorized = it.hasUsedUncategorized || it.catchAll.isUncategorized || sanitized.isUncategorized) }
  }

  /** Stores [rule] for the folder, or forgets the folder's rule when null. */
  fun setGroupSizeRule(chatFolderId: ChatFolderId, rule: CollieGroupSizeRule?) {
    val key = chatFolderId.toString()
    update { overlay ->
      val folders = if (rule == null) overlay.folders - key else overlay.folders + (key to FolderRules(rule))
      overlay.copy(folders = folders)
    }
  }

  /** Forgets the rules of a folder that was deleted here or by a Storage Service tombstone. */
  fun prune(chatFolderId: ChatFolderId) {
    if (overlay().folders.containsKey(chatFolderId.toString())) {
      setGroupSizeRule(chatFolderId, null)
    }
  }

  /** Forgets the rules of every folder not in [liveFolderIds]. */
  fun pruneAllExcept(liveFolderIds: Collection<ChatFolderId>) {
    val live = liveFolderIds.map { it.toString() }.toSet()
    if (overlay().folders.keys.any { it !in live }) {
      update { it.copy(folders = it.folders.filterKeys { key -> key in live }) }
    }
  }

  @Synchronized
  private fun update(transform: (Overlay) -> Overlay) {
    val current = overlay()
    val next = transform(current)
    if (next == current) {
      return
    }
    val raw = json.encodeToString(Overlay.serializer(), next)
    SignalStore.collieChatFolders.overlayJson = raw
    cachedJson = raw
    cachedOverlay = next
    AppDependencies.databaseObserver.notifyChatFolderObservers()
    AppDependencies.databaseObserver.notifyConversationListListeners()
  }
}
