/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.chats.folders

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.thoughtcrime.securesms.collie.criteria.ChatFolderCriteria
import org.thoughtcrime.securesms.collie.criteria.ChatFolderCriteriaAdapter
import org.thoughtcrime.securesms.collie.criteria.ChatFolderVisibility
import org.thoughtcrime.securesms.collie.criteria.CollieCriteriaSpec
import org.thoughtcrime.securesms.collie.criteria.CriteriaField
import org.thoughtcrime.securesms.collie.criteria.CriteriaOperator
import org.thoughtcrime.securesms.collie.criteria.CriteriaValidator
import org.thoughtcrime.securesms.collie.criteria.FolderResolver
import org.thoughtcrime.securesms.collie.criteria.GroupSizeRule
import org.thoughtcrime.securesms.collie.criteria.ResolvedFolder
import org.thoughtcrime.securesms.collie.criteria.SmartChatFolderConfig
import org.thoughtcrime.securesms.collie.criteria.SmartChatTabsCriteriaBridge
import org.thoughtcrime.securesms.collie.criteria.SortKey
import java.text.BreakIterator

/**
 * Smart chat tabs: device-local rules layered over Signal's synced chat folders. The synced folder records are never
 * changed by these rules; they live in [CollieChatFolderRulesStore] and are joined back in when folders are read.
 *
 * Collie Desktop evaluates the same rules the same way; keep [CollieChatFolderEvaluator] and the SQL in
 * `CollieChatFolderSql` in step with it.
 */

/**
 * Bounds on a group's active full member count (self included, pending, requesting and banned people excluded).
 * Both bounds are inclusive. A group whose membership is unknown (no member rows) never satisfies a bound.
 */
@Serializable
@Parcelize
data class CollieGroupSizeRule(
  val minMembers: Int? = null,
  val maxMembers: Int? = null
) : Parcelable {

  fun accepts(activeMemberCount: Int): Boolean {
    return activeMemberCount > 0 &&
      (minMembers == null || activeMemberCount >= minMembers) &&
      (maxMembers == null || activeMemberCount <= maxMembers)
  }

  enum class Problem {
    /** A bound is below [MIN_BOUND]. */
    BELOW_MINIMUM,

    /** The minimum is above the maximum. */
    MIN_ABOVE_MAX
  }

  companion object {
    const val MIN_BOUND = 2

    /** The rule for these bounds, or null when neither is set, which means every group. */
    fun of(minMembers: Int?, maxMembers: Int?): CollieGroupSizeRule? {
      return if (minMembers == null && maxMembers == null) null else CollieGroupSizeRule(minMembers, maxMembers)
    }

    fun validate(minMembers: Int?, maxMembers: Int?): Problem? {
      return when {
        (minMembers != null && minMembers < MIN_BOUND) || (maxMembers != null && maxMembers < MIN_BOUND) -> Problem.BELOW_MINIMUM
        minMembers != null && maxMembers != null && minMembers > maxMembers -> Problem.MIN_ABOVE_MAX
        else -> null
      }
    }
  }
}

/** What the built-in "All chats" folder shows. */
@Serializable
enum class CollieCatchAllMode {
  /** Stock Signal: every unarchived chat. */
  @SerialName("all")
  ALL,

  /** Only chats that no categorizing folder matches, under a name the person chooses. */
  @SerialName("uncategorized")
  UNCATEGORIZED
}

/** Device-local settings for the built-in "All chats" tab. The defaults are stock Signal behavior. */
@Serializable
data class CollieCatchAllConfig(
  val mode: CollieCatchAllMode = CollieCatchAllMode.ALL,
  /** Blank means the localized default name, "Other". */
  val customName: String = "",
  val hideWhenEmpty: Boolean = true
) {
  val isUncategorized: Boolean
    get() = mode == CollieCatchAllMode.UNCATEGORIZED

  /** The tab name: the trimmed custom name capped at [NAME_LIMIT] characters, or [defaultName] when blank. */
  fun displayName(defaultName: String): String {
    return capCatchAllName(customName.trim()).trim().ifEmpty { defaultName }
  }

  companion object {
    /** Matches the folder name limit, counted in user-perceived characters so an emoji is never split. */
    const val NAME_LIMIT = 32

    fun capCatchAllName(name: String): String = takeGraphemes(name, NAME_LIMIT)

    /** Counts extended grapheme clusters in [text], matching [takeGraphemes]. */
    fun countGraphemes(text: String): Int {
      val iterator = BreakIterator.getCharacterInstance()
      iterator.setText(text)
      var count = 0
      while (iterator.next() != BreakIterator.DONE) {
        count++
      }
      return count
    }

    /** The first [limit] extended grapheme clusters of [text]. */
    fun takeGraphemes(text: String, limit: Int): String {
      val iterator = BreakIterator.getCharacterInstance()
      iterator.setText(text)
      var end = 0
      var count = 0
      while (count < limit) {
        val next = iterator.next()
        if (next == BreakIterator.DONE) {
          return text
        }
        end = next
        count++
      }
      return text.substring(0, end)
    }
  }
}

/** The facts about one unarchived chat that folder rules look at. */
data class CollieChatFacts(
  val threadId: Long,
  val recipientId: Long,
  val kind: Kind,
  /** Rows in `group_membership` for a group, 0 for anything else or when membership is unknown. */
  val activeMemberCount: Int,
  val isUnread: Boolean,
  val isMuted: Boolean,
  val title: String? = null,
  val hasUnreadMention: Boolean = false,
  val isPinned: Boolean = false,
  val isInContacts: Boolean = false,
  val hasDisappearingTimer: Boolean = false,
  val lastActivityMs: Long? = null,
  val isSelf: Boolean = false
) {
  enum class Kind {
    INDIVIDUAL,
    GROUP_V2,
    OTHER
  }
}

/** Kotlin twin of the folder SQL, used for live previews and checked against the SQL in tests. */
object CollieChatFolderEvaluator {

  /** Attaches the synced folder's explicit include/exclude thread IDs onto a device-local criteria spec. */
  fun withFolderExceptions(spec: CollieCriteriaSpec, folder: ChatFolderRecord): CollieCriteriaSpec {
    return spec.copy(
      alwaysIncludeIds = folder.includedChats.map(Long::toString),
      alwaysExcludeIds = folder.excludedChats.map(Long::toString)
    )
  }

  /** Strips explicit chat ID overrides so synced folder records remain the sole source of truth for exceptions. */
  fun stripExceptions(spec: CollieCriteriaSpec): CollieCriteriaSpec {
    return if (spec.alwaysIncludeIds.isEmpty() && spec.alwaysExcludeIds.isEmpty()) {
      spec
    } else {
      spec.copy(alwaysIncludeIds = emptyList(), alwaysExcludeIds = emptyList())
    }
  }

  /**
   * True when every chat matched by [spec] must be unread (matching Collie Desktop `isUnreadOnlyCriteria`).
   * Unread-only triage folders do not count as categorizing folders for the catch-all tab.
   */
  fun isUnreadOnlyCriteria(spec: CollieCriteriaSpec): Boolean {
    return spec.except.any { condition ->
      condition.knownField == CriteriaField.CHAT_IS_UNREAD && condition.knownOperator == CriteriaOperator.IS_FALSE
    } || (
      spec.matchGroups.isNotEmpty() &&
        spec.matchGroups.all { group ->
          group.conditions.any { condition ->
            condition.knownOperator == CriteriaOperator.IS_TRUE &&
              (condition.knownField == CriteriaField.CHAT_IS_UNREAD || condition.knownField == CriteriaField.CHAT_HAS_UNREAD_MENTION)
          }
        }
      )
  }

  /**
   * True when [spec] has at least one matching source (match group or always-included chat), no empty match groups,
   * every condition is valid, and `nearestToArea` sorts carry a valid anchor (matching Collie Desktop `isReadyCriteria`).
   */
  fun isReadyCriteria(spec: CollieCriteriaSpec): Boolean {
    if (spec.matchGroups.isEmpty() && spec.alwaysIncludeIds.isEmpty()) return false
    if (spec.matchGroups.any { it.conditions.isEmpty() }) return false
    val allConditions = spec.matchGroups.flatMap { it.conditions } + spec.except
    if (allConditions.any { CriteriaValidator.conditionIssue(spec.domain, it) != null }) return false
    if (spec.sort.knownKey == SortKey.NEAREST_TO_AREA) {
      val anchor = spec.sort.anchor ?: return false
      if (anchor.lat !in -90.0..90.0 || anchor.lng !in -180.0..180.0) return false
    }
    return true
  }

  /** Builds a [FolderResolver] for `chat.inFolder` over all active non-ALL folders. */
  fun folderResolver(folders: List<ChatFolderRecord>): FolderResolver {
    val byId = folders
      .filter { it.folderType != ChatFolderRecord.FolderType.ALL && it.deletedTimestampMs == 0L }
      .associate { folder ->
        val resolved = if (folder.criteria != null) {
          ResolvedFolder(
            spec = withFolderExceptions(folder.criteria, folder),
            visibility = ChatFolderVisibility(showOnlyUnread = folder.showUnread, showMutedChats = folder.showMutedChats)
          )
        } else {
          ChatFolderCriteriaAdapter.fromChatFolderConfig(
            SmartChatFolderConfig(
              includeAllIndividualChats = folder.showIndividualChats,
              includeAllGroupChats = folder.showGroupChats,
              groupSizeRule = folder.groupSizeRule?.let { GroupSizeRule(it.minMembers ?: if (it.maxMembers == null) 1 else null, it.maxMembers) },
              includedChats = folder.includedChats.map(Long::toString),
              excludedChats = folder.excludedChats.map(Long::toString),
              showOnlyUnread = folder.showUnread,
              showMutedChats = folder.showMutedChats
            )
          ).asResolvedFolder()
        }
        folder.chatFolderId.toString() to resolved
      }
    return FolderResolver { id -> byId[id] }
  }

  /** Explicit exclusion, then explicit inclusion, then the chat-type and group-size rules. */
  fun matchesBase(folder: ChatFolderRecord, chat: CollieChatFacts): Boolean {
    if (chat.threadId in folder.excludedChats) return false
    if (chat.threadId in folder.includedChats) return true
    return when (chat.kind) {
      CollieChatFacts.Kind.INDIVIDUAL -> folder.showIndividualChats
      CollieChatFacts.Kind.GROUP_V2 -> {
        val rule = folder.groupSizeRule
        when {
          rule != null -> rule.accepts(chat.activeMemberCount)
          else -> folder.showGroupChats
        }
      }
      CollieChatFacts.Kind.OTHER -> false
    }
  }

  /** Whether [chat] shows in the non-ALL [folder], including its unread-only and muted filters. */
  fun matches(folder: ChatFolderRecord, chat: CollieChatFacts, allFolders: List<ChatFolderRecord> = emptyList()): Boolean {
    val resolver = if (folder.criteria != null && allFolders.isNotEmpty()) {
      folderResolver(allFolders)
    } else {
      FolderResolver.NONE
    }
    return matches(folder, chat, resolver)
  }

  /** Whether [chat] shows in the non-ALL [folder], reusing a prebuilt [resolver] for `chat.inFolder` lookups. */
  fun matches(folder: ChatFolderRecord, chat: CollieChatFacts, resolver: FolderResolver): Boolean {
    if (folder.folderType == ChatFolderRecord.FolderType.ALL) return true
    val criteria = folder.criteria
    if (criteria != null) {
      val resolved = ChatFolderCriteria(
        spec = withFolderExceptions(criteria, folder),
        visibility = ChatFolderVisibility(showOnlyUnread = folder.showUnread, showMutedChats = folder.showMutedChats)
      )
      return ChatFolderCriteriaAdapter.evaluateChatFolderWithVisibility(
        criteria = resolved,
        item = SmartChatTabsCriteriaBridge.item(chat),
        folders = resolver,
        folderId = folder.chatFolderId.toString()
      ).visible
    }
    if (!matchesBase(folder, chat)) return false
    if (folder.showUnread && !chat.isUnread) return false
    if (!folder.showMutedChats && chat.isMuted) return false
    return true
  }

  /** Folders that make a chat "categorized". Unread-only folders are triage views, not categories. */
  fun categorizingFolders(folders: List<ChatFolderRecord>): List<ChatFolderRecord> {
    return folders.filter { folder ->
      folder.folderType != ChatFolderRecord.FolderType.ALL &&
        !folder.showUnread &&
        folder.deletedTimestampMs == 0L &&
        (folder.criteria == null || !isUnreadOnlyCriteria(folder.criteria))
    }
  }

  fun isUncategorized(chat: CollieChatFacts, folders: List<ChatFolderRecord>): Boolean {
    val categorizing = categorizingFolders(folders)
    val resolver = if (categorizing.any { it.criteria != null }) folderResolver(folders) else FolderResolver.NONE
    return categorizing.none { matches(it, chat, resolver) }
  }

  /** Whether [chat] shows in the built-in tab under [config]. */
  fun matchesCatchAll(chat: CollieChatFacts, folders: List<ChatFolderRecord>, config: CollieCatchAllConfig): Boolean {
    return !config.isUncategorized || isUncategorized(chat, folders)
  }

  /** The tabs to show, in order: the catch-all tab drops out when it is set to hide and nothing is uncategorized. */
  fun <T> visibleTabs(tabs: List<T>, isCatchAll: (T) -> Boolean, config: CollieCatchAllConfig, uncategorizedCount: Int): List<T> {
    if (!config.isUncategorized || !config.hideWhenEmpty || uncategorizedCount > 0) return tabs
    return tabs.filterNot(isCatchAll)
  }

  /** The tab to select: the current one while it is visible, else the first visible tab. */
  fun <T> selectTab(visible: List<T>, currentId: Long, id: (T) -> Long): T? {
    return visible.firstOrNull { id(it) == currentId } ?: visible.firstOrNull()
  }

  data class MatchCount(val direct: Int, val groups: Int, val other: Int) {
    val total: Int get() = direct + groups + other
  }

  /** How many of [chats] the folder shows, split by chat kind. */
  fun countMatches(folder: ChatFolderRecord, chats: List<CollieChatFacts>, allFolders: List<ChatFolderRecord> = emptyList()): MatchCount {
    val resolver = if (folder.criteria != null && allFolders.isNotEmpty()) {
      folderResolver(allFolders)
    } else {
      FolderResolver.NONE
    }
    var direct = 0
    var groups = 0
    var other = 0
    chats.filter { matches(folder, it, resolver) }.forEach {
      when (it.kind) {
        CollieChatFacts.Kind.INDIVIDUAL -> direct++
        CollieChatFacts.Kind.GROUP_V2 -> groups++
        CollieChatFacts.Kind.OTHER -> other++
      }
    }
    return MatchCount(direct, groups, other)
  }
}
