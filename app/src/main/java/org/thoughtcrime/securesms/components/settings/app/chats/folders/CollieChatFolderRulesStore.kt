/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.chats.folders

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.collie.criteria.CollieCriteriaJson
import org.thoughtcrime.securesms.collie.criteria.CollieCriteriaSpec
import org.thoughtcrime.securesms.collie.criteria.CriteriaDomain
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.flags.CollieFlags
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
  data class FolderRules(
    val groupSizeRule: CollieGroupSizeRule? = null,
    val criteria: JsonObject? = null
  )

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

  fun criteria(chatFolderId: ChatFolderId): CollieCriteriaSpec? {
    val raw = overlay().folders[chatFolderId.toString()]?.criteria ?: return null
    return try {
      CollieCriteriaJson.parse(raw)
        .takeIf { it.domain == CriteriaDomain.CHAT }
        ?.let { CollieChatFolderEvaluator.stripExceptions(it) }
    } catch (e: IllegalArgumentException) {
      Log.w(TAG, "Unreadable chat folder criteria, ignoring", e)
      null
    }
  }

  /** Whether any device-local folder currently defines advanced criteria that may depend on recipient attributes. */
  @JvmStatic
  fun hasAnyCriteria(): Boolean {
    if (!CollieFlags.smartChatTabs || !CollieFlags.criteriaRuleBuilder) {
      return false
    }
    return runCatching { overlay().folders.values.any { it.criteria != null } }.getOrDefault(false)
  }

  fun setCatchAll(config: CollieCatchAllConfig) {
    val sanitized = config.copy(customName = CollieCatchAllConfig.capCatchAllName(config.customName.trim()))
    update { it.copy(catchAll = sanitized, hasUsedUncategorized = it.hasUsedUncategorized || it.catchAll.isUncategorized || sanitized.isUncategorized) }
  }

  /** Stores both [groupSizeRule] and device-local [criteria] (with explicit includes/excludes stripped), or forgets the entry when both are null. */
  fun setFolderRules(chatFolderId: ChatFolderId, groupSizeRule: CollieGroupSizeRule?, criteria: CollieCriteriaSpec?) {
    val key = chatFolderId.toString()
    val encodedCriteria = criteria
      ?.takeIf { it.domain == CriteriaDomain.CHAT }
      ?.let { CollieCriteriaJson.toJson(CollieChatFolderEvaluator.stripExceptions(it)) }
    update { overlay ->
      val folders = if (groupSizeRule == null && encodedCriteria == null) {
        overlay.folders - key
      } else {
        overlay.folders + (key to FolderRules(groupSizeRule = groupSizeRule, criteria = encodedCriteria))
      }
      overlay.copy(folders = folders)
    }
  }

  /** Stores [rule] for the folder while keeping any stored criteria, or forgets the folder's entry when both are null. */
  fun setGroupSizeRule(chatFolderId: ChatFolderId, rule: CollieGroupSizeRule?) {
    val key = chatFolderId.toString()
    update { overlay ->
      val existingCriteria = overlay.folders[key]?.criteria
      val folders = if (rule == null && existingCriteria == null) {
        overlay.folders - key
      } else {
        overlay.folders + (key to FolderRules(groupSizeRule = rule, criteria = existingCriteria))
      }
      overlay.copy(folders = folders)
    }
  }

  /** Forgets the rules of a folder that was deleted here or by a Storage Service tombstone. */
  fun prune(chatFolderId: ChatFolderId) {
    val key = chatFolderId.toString()
    if (overlay().folders.containsKey(key)) {
      update { it.copy(folders = it.folders - key) }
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
