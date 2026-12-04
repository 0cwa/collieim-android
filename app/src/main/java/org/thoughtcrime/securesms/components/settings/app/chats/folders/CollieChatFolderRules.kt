/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.chats.folders

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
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
  val isMuted: Boolean
) {
  enum class Kind {
    INDIVIDUAL,
    GROUP_V2,
    OTHER
  }
}

/** Kotlin twin of the folder SQL, used for live previews and checked against the SQL in tests. */
object CollieChatFolderEvaluator {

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
  fun matches(folder: ChatFolderRecord, chat: CollieChatFacts): Boolean {
    if (folder.folderType == ChatFolderRecord.FolderType.ALL) return true
    if (!matchesBase(folder, chat)) return false
    if (folder.showUnread && !chat.isUnread) return false
    if (!folder.showMutedChats && chat.isMuted) return false
    return true
  }

  /** Folders that make a chat "categorized". Unread-only folders are triage views, not categories. */
  fun categorizingFolders(folders: List<ChatFolderRecord>): List<ChatFolderRecord> {
    return folders.filter { it.folderType != ChatFolderRecord.FolderType.ALL && !it.showUnread && it.deletedTimestampMs == 0L }
  }

  fun isUncategorized(chat: CollieChatFacts, folders: List<ChatFolderRecord>): Boolean {
    return categorizingFolders(folders).none { matches(it, chat) }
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
  fun countMatches(folder: ChatFolderRecord, chats: List<CollieChatFacts>): MatchCount {
    var direct = 0
    var groups = 0
    var other = 0
    chats.filter { matches(folder, it) }.forEach {
      when (it.kind) {
        CollieChatFacts.Kind.INDIVIDUAL -> direct++
        CollieChatFacts.Kind.GROUP_V2 -> groups++
        CollieChatFacts.Kind.OTHER -> other++
      }
    }
    return MatchCount(direct, groups, other)
  }
}
