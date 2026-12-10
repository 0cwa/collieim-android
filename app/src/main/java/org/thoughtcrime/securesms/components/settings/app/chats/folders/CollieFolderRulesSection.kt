/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.chats.folders

import android.content.res.Resources
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.signal.appsettings.asCollieSettingTitle
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.Previews
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.avatar.AvatarImage
import org.thoughtcrime.securesms.collie.criteria.ChatCriteriaItem
import org.thoughtcrime.securesms.collie.criteria.ChatFolderVisibility
import org.thoughtcrime.securesms.collie.criteria.CriteriaDomain
import org.thoughtcrime.securesms.collie.criteria.CriteriaField
import org.thoughtcrime.securesms.collie.criteria.SmartChatTabsCriteriaBridge
import org.thoughtcrime.securesms.collie.criteria.ui.CollieRuleBuilder
import org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderEvent
import org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderState
import org.thoughtcrime.securesms.flags.CollieFlags

/**
 * The group chat choice being edited, with the raw text of its member count fields, so a half-typed bound can be
 * shown and checked before it reaches the folder.
 */
data class CollieGroupRuleDraft(
  val choice: Choice = Choice.NONE,
  val minText: String = "",
  val maxText: String = ""
) {
  enum class Choice {
    NONE,
    ALL,
    SMALL,
    LARGE,
    CUSTOM
  }

  private val minMembers: Int? get() = minText.trim().toIntOrNull()
  private val maxMembers: Int? get() = maxText.trim().toIntOrNull()

  /** Why the draft can't be saved, or null when it can. */
  val problem: CollieGroupSizeRule.Problem?
    get() = when (choice) {
      Choice.NONE, Choice.ALL -> null
      Choice.SMALL -> if (maxMembers == null) CollieGroupSizeRule.Problem.BELOW_MINIMUM else CollieGroupSizeRule.validate(null, maxMembers)
      Choice.LARGE -> if (minMembers == null) CollieGroupSizeRule.Problem.BELOW_MINIMUM else CollieGroupSizeRule.validate(minMembers, null)
      Choice.CUSTOM -> when {
        minText.isNotBlank() && minMembers == null -> CollieGroupSizeRule.Problem.BELOW_MINIMUM
        maxText.isNotBlank() && maxMembers == null -> CollieGroupSizeRule.Problem.BELOW_MINIMUM
        else -> CollieGroupSizeRule.validate(minMembers, maxMembers)
      }
    }

  /** [folder] with this group choice applied. Call only when [problem] is null. */
  fun applyTo(folder: ChatFolderRecord): ChatFolderRecord {
    return when (choice) {
      Choice.NONE -> folder.copy(showGroupChats = false, groupSizeRule = null)
      Choice.ALL -> folder.copy(showGroupChats = true, groupSizeRule = null)
      Choice.SMALL -> folder.copy(showGroupChats = true, groupSizeRule = CollieGroupSizeRule.of(null, maxMembers))
      Choice.LARGE -> folder.copy(showGroupChats = true, groupSizeRule = CollieGroupSizeRule.of(minMembers, null))
      // An empty custom range means every group.
      Choice.CUSTOM -> folder.copy(showGroupChats = true, groupSizeRule = CollieGroupSizeRule.of(minMembers, maxMembers))
    }
  }

  /** The same draft with [choice] selected, filling in a starting bound for a size choice. */
  fun select(choice: Choice): CollieGroupRuleDraft {
    return when (choice) {
      Choice.SMALL -> copy(choice = choice, maxText = maxText.ifBlank { DEFAULT_SMALL_MAX.toString() })
      Choice.LARGE -> copy(choice = choice, minText = minText.ifBlank { DEFAULT_LARGE_MIN.toString() })
      else -> copy(choice = choice)
    }
  }

  companion object {
    const val DEFAULT_SMALL_MAX = 6
    const val DEFAULT_LARGE_MIN = 7

    fun from(folder: ChatFolderRecord): CollieGroupRuleDraft {
      val rule = folder.groupSizeRule
      return when {
        rule == null && folder.showGroupChats -> CollieGroupRuleDraft(Choice.ALL)
        rule == null -> CollieGroupRuleDraft(Choice.NONE)
        rule.minMembers == null -> CollieGroupRuleDraft(Choice.SMALL, maxText = rule.maxMembers.toString())
        rule.maxMembers == null -> CollieGroupRuleDraft(Choice.LARGE, minText = rule.minMembers.toString())
        else -> CollieGroupRuleDraft(Choice.CUSTOM, minText = rule.minMembers.toString(), maxText = rule.maxMembers.toString())
      }
    }
  }
}

/** A one-line description of what a folder holds, such as "Direct messages · Groups (≤ 6) · +1 included". */
fun collieFolderSummary(folder: ChatFolderRecord, resources: Resources): String {
  val parts = mutableListOf<String>()
  if (CollieFlags.criteriaRuleBuilder && folder.criteria != null) {
    parts += resources.getString(R.string.CollieSmartTabs__advanced_rules)
  } else {
    if (folder.showIndividualChats) {
      parts += resources.getString(R.string.CollieSmartTabs__summary_direct)
    }

    val rule = folder.groupSizeRule
    when {
      rule != null && rule.minMembers != null && rule.maxMembers != null -> parts += resources.getString(R.string.CollieSmartTabs__summary_groups_range, rule.minMembers, rule.maxMembers)
      rule?.maxMembers != null -> parts += resources.getString(R.string.CollieSmartTabs__summary_groups_max, rule.maxMembers)
      rule?.minMembers != null -> parts += resources.getString(R.string.CollieSmartTabs__summary_groups_min, rule.minMembers)
      folder.showGroupChats -> parts += resources.getString(R.string.CollieSmartTabs__summary_groups)
    }
  }

  if (folder.includedChats.isNotEmpty()) {
    parts += resources.getString(R.string.CollieSmartTabs__summary_included, folder.includedChats.size)
  }
  if (folder.excludedChats.isNotEmpty()) {
    parts += resources.getString(R.string.CollieSmartTabs__summary_excluded, folder.excludedChats.size)
  }
  if (folder.showUnread) {
    parts += resources.getString(R.string.CollieSmartTabs__summary_unread_only)
  }

  return parts.joinToString(separator = resources.getString(R.string.CollieSmartTabs__summary_separator))
}

/** The subtitle of the built-in tab's row in chat folder settings. */
fun collieCatchAllSummary(config: CollieCatchAllConfig, uncategorizedCount: Int, resources: Resources): String {
  if (!config.isUncategorized) {
    return resources.getString(R.string.CollieSmartTabs__shows_every_chat)
  }

  val mode = if (config.hideWhenEmpty) {
    resources.getString(R.string.CollieSmartTabs__uncategorized_hides_when_empty)
  } else {
    resources.getString(R.string.CollieSmartTabs__uncategorized_chats)
  }
  val count = if (config.hideWhenEmpty && uncategorizedCount == 0) {
    resources.getString(R.string.CollieSmartTabs__hidden_zero)
  } else {
    resources.getQuantityString(R.plurals.ChatFoldersFragment__d_chats, uncategorizedCount, uncategorizedCount)
  }
  return mode + resources.getString(R.string.CollieSmartTabs__summary_separator) + count
}

/** The folder [state] is editing, as it would be saved, with chat exceptions resolved to thread IDs for previews. */
fun collieFolderPreview(state: ChatFoldersSettingsState): ChatFolderRecord {
  val included = state.currentFolder.includedRecipients.map { it.id.toLong() }.toSet()
  val excluded = state.currentFolder.excludedRecipients.map { it.id.toLong() }.toSet()
  return state.currentFolder.folderRecord.copy(
    folderType = ChatFolderRecord.FolderType.CUSTOM,
    includedChats = state.collieChatFacts.filter { it.recipientId in included }.map { it.threadId },
    excludedChats = state.collieChatFacts.filter { it.recipientId in excluded }.map { it.threadId }
  )
}

/**
 * Automatic rules for a folder: every direct message, and which groups by size, with a live count of the chats the
 * folder would show.
 */
@Composable
fun CollieAutomaticRulesSection(
  state: ChatFoldersSettingsState,
  onToggleDirectMessages: (Boolean) -> Unit,
  onGroupRuleChange: (CollieGroupRuleDraft) -> Unit,
  headerAction: (@Composable () -> Unit)? = null
) {
  val folder = state.currentFolder.folderRecord
  val draft = state.collieGroupRuleDraft

  Column {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier
        .fillMaxWidth()
        .padding(top = 16.dp, bottom = 4.dp, start = 24.dp, end = 16.dp)
    ) {
      Text(
        text = stringResource(R.string.CollieSmartTabs__automatic_rules).asCollieSettingTitle(),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.weight(1f)
      )
      headerAction?.invoke()
    }

    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier
        .fillMaxWidth()
        .toggleable(value = folder.showIndividualChats, role = Role.Switch, onValueChange = onToggleDirectMessages)
        .defaultMinSize(minHeight = 56.dp)
        .padding(horizontal = 24.dp)
        .testTag(CollieSmartTabsTestTags.DIRECT_MESSAGES)
    ) {
      Text(
        text = stringResource(R.string.CollieSmartTabs__direct_messages).asCollieSettingTitle(),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.weight(1f)
      )
      Switch(checked = folder.showIndividualChats, onCheckedChange = null)
    }

    Text(
      text = stringResource(R.string.CollieSmartTabs__group_chats).asCollieSettingTitle(),
      style = MaterialTheme.typography.bodyLarge,
      modifier = Modifier.padding(start = 24.dp, top = 8.dp, bottom = 4.dp)
    )

    CollieGroupRuleDraft.Choice.entries.forEach { choice ->
      GroupChoiceRow(
        choice = choice,
        draft = draft,
        onSelect = { onGroupRuleChange(draft.select(choice)) },
        onDraftChange = onGroupRuleChange
      )
    }

    draft.problem?.let { problem ->
      Text(
        text = stringResource(
          when (problem) {
            CollieGroupSizeRule.Problem.BELOW_MINIMUM -> R.string.CollieSmartTabs__error_below_minimum
            CollieGroupSizeRule.Problem.MIN_ABOVE_MAX -> R.string.CollieSmartTabs__error_min_above_max
          }
        ),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp)
      )
    }

    val preview = collieFolderPreview(state)
    val count = remember(preview, state.collieChatFacts) { CollieChatFolderEvaluator.countMatches(preview, state.collieChatFacts) }
    Text(
      text = pluralStringResource(R.plurals.CollieSmartTabs__matches_d_chats, count.total, count.total, count.direct, count.groups),
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier
        .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 8.dp)
        .testTag(CollieSmartTabsTestTags.MATCH_COUNT)
    )
  }
}

/**
 * Advanced criteria rule builder for a chat folder, with live preview over [ChatFoldersSettingsState.collieChatFacts],
 * synced folder exceptions re-attached for previewing, and a header button to return to simple rules.
 */
@Composable
fun CollieAdvancedRulesSection(
  state: ChatFoldersSettingsState,
  ruleBuilderState: RuleBuilderState,
  onRuleBuilderEvent: (RuleBuilderEvent) -> Unit,
  onExitAdvancedRules: () -> Unit,
  previewItemAvatar: (@Composable (CollieChatFacts) -> Unit)? = null
) {
  val folder = state.currentFolder.folderRecord
  val previewFolder = collieFolderPreview(state)
  val effectiveState = remember(ruleBuilderState, previewFolder.includedChats, previewFolder.excludedChats) {
    ruleBuilderState.copy(
      spec = CollieChatFolderEvaluator.withFolderExceptions(ruleBuilderState.spec, previewFolder)
    )
  }
  val factsByThreadId = remember(state.collieChatFacts) {
    state.collieChatFacts.associateBy { it.threadId.toString() }
  }
  val previewItems = remember(state.collieChatFacts) {
    state.collieChatFacts.map { SmartChatTabsCriteriaBridge.item(it) }
  }
  val folderResolver = remember(state.folders) {
    CollieChatFolderEvaluator.folderResolver(state.folders)
  }
  val folderNamesById = remember(state.folders) {
    state.folders
      .filter { it.folderType != ChatFolderRecord.FolderType.ALL && it.deletedTimestampMs == 0L }
      .associate { it.chatFolderId.toString() to it.name }
  }
  val selectableFolderIds = remember(state.folders, folder.chatFolderId) {
    state.folders
      .filter {
        it.folderType != ChatFolderRecord.FolderType.ALL &&
          it.deletedTimestampMs == 0L &&
          it.chatFolderId != folder.chatFolderId
      }
      .map { it.chatFolderId.toString() }
  }
  val availableFields = remember(selectableFolderIds) {
    val allChatFields = CriteriaField.forDomain(CriteriaDomain.CHAT)
    if (selectableFolderIds.isEmpty()) {
      allChatFields.filterNot { it == CriteriaField.CHAT_IN_FOLDER }
    } else {
      allChatFields
    }
  }
  val fieldOptions = remember(selectableFolderIds) {
    mapOf(CriteriaField.CHAT_IN_FOLDER to selectableFolderIds)
  }
  val visibility = remember(folder.showUnread, folder.showMutedChats) {
    ChatFolderVisibility(showOnlyUnread = folder.showUnread, showMutedChats = folder.showMutedChats)
  }
  val noteToSelfLabel = stringResource(R.string.note_to_self)

  Column(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier
        .fillMaxWidth()
        .padding(top = 16.dp, bottom = 4.dp, start = 24.dp, end = 16.dp)
    ) {
      Text(
        text = stringResource(R.string.CollieSmartTabs__automatic_rules).asCollieSettingTitle(),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.weight(1f)
      )
      TextButton(
        onClick = onExitAdvancedRules,
        modifier = Modifier.testTag(CollieSmartTabsTestTags.SIMPLE_RULES)
      ) {
        Text(text = stringResource(R.string.CollieSmartTabs__simple_rules))
      }
    }

    CollieRuleBuilder(
      state = effectiveState,
      onEvent = onRuleBuilderEvent,
      items = previewItems,
      itemLabel = { item ->
        val facts = factsByThreadId[item.id]
        when {
          facts?.isSelf == true -> noteToSelfLabel
          !facts?.title.isNullOrBlank() -> facts!!.title!!
          else -> (item as? ChatCriteriaItem)?.title?.takeIf { it.isNotBlank() } ?: item.id
        }
      },
      folders = folderResolver,
      folderId = folder.chatFolderId.toString(),
      visibility = visibility,
      valueLabel = { field, value ->
        if (field == CriteriaField.CHAT_IN_FOLDER) folderNamesById[value] ?: value else value
      },
      showSort = true,
      fieldOptions = fieldOptions,
      availableFields = availableFields,
      itemAvatar = { item ->
        val facts = factsByThreadId[item.id]
        if (facts != null && previewItemAvatar != null) {
          previewItemAvatar(facts)
        } else if (LocalInspectionMode.current || facts == null || facts.recipientId <= 0L) {
          Icon(
            imageVector = ImageVector.vectorResource(
              if (facts?.kind == CollieChatFacts.Kind.GROUP_V2) R.drawable.symbol_group_light_20 else R.drawable.symbol_person_fill_24
            ),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
          )
        } else {
          AvatarImage(
            recipientId = RecipientId.from(facts.recipientId),
            modifier = Modifier.fillMaxSize(),
            useProfile = false
          )
        }
      }
    )
  }
}

@Composable
private fun GroupChoiceRow(
  choice: CollieGroupRuleDraft.Choice,
  draft: CollieGroupRuleDraft,
  onSelect: () -> Unit,
  onDraftChange: (CollieGroupRuleDraft) -> Unit
) {
  val selected = draft.choice == choice
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
      .padding(horizontal = 12.dp)
      .testTag(CollieSmartTabsTestTags.GROUPS_PREFIX + choice.name.lowercase())
  ) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
      RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(horizontal = 12.dp))
      Text(
        text = stringResource(
          when (choice) {
            CollieGroupRuleDraft.Choice.NONE -> R.string.CollieSmartTabs__groups_none
            CollieGroupRuleDraft.Choice.ALL -> R.string.CollieSmartTabs__groups_all
            CollieGroupRuleDraft.Choice.SMALL -> R.string.CollieSmartTabs__groups_small
            CollieGroupRuleDraft.Choice.LARGE -> R.string.CollieSmartTabs__groups_large
            CollieGroupRuleDraft.Choice.CUSTOM -> R.string.CollieSmartTabs__groups_custom
          }
        ),
        style = MaterialTheme.typography.bodyLarge
      )
    }

    if (selected) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(start = 56.dp, bottom = 8.dp)
      ) {
        when (choice) {
          CollieGroupRuleDraft.Choice.SMALL -> {
            Text(stringResource(R.string.CollieSmartTabs__up_to), modifier = Modifier.padding(end = 8.dp))
            BoundField(draft.maxText, CollieSmartTabsTestTags.MAX_FIELD) { onDraftChange(draft.copy(maxText = it)) }
            Text(stringResource(R.string.CollieSmartTabs__members), modifier = Modifier.padding(start = 8.dp))
          }
          CollieGroupRuleDraft.Choice.LARGE -> {
            BoundField(draft.minText, CollieSmartTabsTestTags.MIN_FIELD) { onDraftChange(draft.copy(minText = it)) }
            Text(stringResource(R.string.CollieSmartTabs__or_more_members), modifier = Modifier.padding(start = 8.dp))
          }
          CollieGroupRuleDraft.Choice.CUSTOM -> {
            BoundField(draft.minText, CollieSmartTabsTestTags.MIN_FIELD, label = stringResource(R.string.CollieSmartTabs__min)) { onDraftChange(draft.copy(minText = it)) }
            Text("–", modifier = Modifier.padding(horizontal = 8.dp))
            BoundField(draft.maxText, CollieSmartTabsTestTags.MAX_FIELD, label = stringResource(R.string.CollieSmartTabs__max)) { onDraftChange(draft.copy(maxText = it)) }
          }
          else -> Unit
        }
      }
    }
  }
}

@Composable
private fun BoundField(value: String, tag: String, label: String? = null, onValueChange: (String) -> Unit) {
  OutlinedTextField(
    value = value,
    onValueChange = { text -> onValueChange(text.filter(Char::isDigit).take(4)) },
    singleLine = true,
    label = label?.let { { Text(it) } },
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    modifier = Modifier
      .width(88.dp)
      .testTag(tag)
  )
}

@DayNightPreviews
@Composable
private fun AutomaticRulesPreview() {
  Previews.Preview {
    CollieAutomaticRulesSection(
      state = ChatFoldersSettingsState(
        currentFolder = ChatFolder(ChatFolderRecord(id = 1, name = "Small", showIndividualChats = true, showGroupChats = true, groupSizeRule = CollieGroupSizeRule(maxMembers = 6))),
        collieGroupRuleDraft = CollieGroupRuleDraft(CollieGroupRuleDraft.Choice.SMALL, maxText = "6")
      ),
      onToggleDirectMessages = {},
      onGroupRuleChange = {}
    )
  }
}
