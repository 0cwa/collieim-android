/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.collie.criteria.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.signal.appsettings.asCollieSettingTitle
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.collie.criteria.ApproximateMode
import org.thoughtcrime.securesms.collie.criteria.ChatCriteriaItem
import org.thoughtcrime.securesms.collie.criteria.ChatFolderVisibility
import org.thoughtcrime.securesms.collie.criteria.ClauseOutcome
import org.thoughtcrime.securesms.collie.criteria.CollieCriteriaEngine
import org.thoughtcrime.securesms.collie.criteria.CriteriaCondition
import org.thoughtcrime.securesms.collie.criteria.CriteriaDomain
import org.thoughtcrime.securesms.collie.criteria.CriteriaEvaluationResult
import org.thoughtcrime.securesms.collie.criteria.CriteriaField
import org.thoughtcrime.securesms.collie.criteria.CriteriaIssueCode
import org.thoughtcrime.securesms.collie.criteria.CriteriaItem
import org.thoughtcrime.securesms.collie.criteria.CriteriaOperator
import org.thoughtcrime.securesms.collie.criteria.CriteriaReasonCode
import org.thoughtcrime.securesms.collie.criteria.CriteriaSorter
import org.thoughtcrime.securesms.collie.criteria.CriteriaStrings
import org.thoughtcrime.securesms.collie.criteria.CriteriaSummaryFormatter
import org.thoughtcrime.securesms.collie.criteria.CriteriaValidator
import org.thoughtcrime.securesms.collie.criteria.CriteriaValue
import org.thoughtcrime.securesms.collie.criteria.FolderResolver
import org.thoughtcrime.securesms.collie.criteria.SortDirection
import org.thoughtcrime.securesms.collie.criteria.SortKey
import org.thoughtcrime.securesms.collie.criteria.TagScope
import org.thoughtcrime.securesms.collie.criteria.ValueKind
import org.thoughtcrime.securesms.collie.criteria.VisibilityReasonCode
import org.signal.core.ui.R as CoreUiR

object CollieRuleBuilderTestTags {
  const val SUMMARY = "collie_rule_summary"
  const val MATCH_COUNT = "collie_rule_match_count"
  const val MATCH_MODE_TOGGLE = "collie_rule_match_mode"
  const val MATCH_MODE_ALL = "collie_rule_match_mode_all"
  const val MATCH_MODE_ANY = "collie_rule_match_mode_any"
  const val ADD_GROUP = "collie_rule_add_group"
  const val ADD_EXCEPTION = "collie_rule_add_exception"
  const val OR_PILL = "collie_rule_or_pill"
  const val EXCEPT_CARD = "collie_rule_except_card"
  const val WHY_INSPECTOR = "collie_rule_why"
  const val EMPTY_GROUP_WARNING = "collie_rule_empty_group_warning"
  const val PREVIEW_SHOW_ALL = "collie_rule_preview_show_all"
  const val SORT_KEY = "collie_rule_sort_key"
  const val SORT_DIRECTION = "collie_rule_sort_direction"
  fun group(index: Int) = "collie_rule_group_$index"
  fun addCondition(groupIndex: Int) = "collie_rule_add_condition_$groupIndex"
  fun condition(groupIndex: Int, conditionIndex: Int) = "collie_rule_condition_${groupIndex}_$conditionIndex"
  fun exception(index: Int) = "collie_rule_exception_$index"
  fun item(id: String) = "collie_rule_item_$id"
  fun itemAvatar(id: String) = "collie_rule_item_avatar_$id"
  fun itemBadge(id: String) = "collie_rule_item_badge_$id"
  fun clause(groupIndex: Int, conditionIndex: Int) = "collie_rule_clause_${groupIndex}_$conditionIndex"
  fun exceptionClause(index: Int) = "collie_rule_exception_clause_$index"
}

internal const val INITIAL_PREVIEW_LIMIT = 6

/** Opens a host-provided map picker and reports the chosen area. */
fun interface AreaPicker {
  fun pick(current: CriteriaValue.Area?, onPicked: (CriteriaValue.Area) -> Unit)
}

/**
 * Edits a [org.thoughtcrime.securesms.collie.criteria.CollieCriteriaSpec] for Chat Tabs or story
 * rules, with a live summary, a dry-run match count over [items] and a "Why?" inspector.
 *
 * Hosts place it inside their own scrolling container.
 *
 * @param visibility Chat Tabs show-only-unread / hide-muted filters, applied after the rule.
 * @param valueLabel names free values (ACIs, group ids, folder ids) in summaries.
 * @param areaPicker map picker for `story.geoArea`; without one the area cannot be changed here.
 * @param itemAvatar optional composable rendering the leading avatar inside a 28dp circular container.
 * @param fieldOptions optional host-provided option ids for discrete fields (e.g. active folder ids for `chat.inFolder`).
 * @param availableFields optional override for the fields offered in the condition picker (filtered to `spec.domain`).
 */
@Composable
fun CollieRuleBuilder(
  state: RuleBuilderState,
  onEvent: (RuleBuilderEvent) -> Unit,
  items: List<CriteriaItem>,
  itemLabel: (CriteriaItem) -> String,
  modifier: Modifier = Modifier,
  folders: FolderResolver = FolderResolver.NONE,
  folderId: String? = null,
  visibility: ChatFolderVisibility? = null,
  valueLabel: (CriteriaField, String) -> String = { _, value -> value },
  areaPicker: AreaPicker? = null,
  showSort: Boolean = true,
  itemAvatar: (@Composable (CriteriaItem) -> Unit)? = null,
  fieldOptions: Map<CriteriaField, List<String>> = emptyMap(),
  availableFields: List<CriteriaField>? = null
) {
  if (!CollieFlags.criteriaRuleBuilder) return
  val context = LocalContext.current
  val spec = state.spec
  val formatter = remember(context, valueLabel) { CriteriaSummaryFormatter(CriteriaStrings.from(context), valueLabel) }
  val evaluations = remember(spec, items, folders, folderId, visibility) {
    val evaluated = CriteriaSorter.sort(items, spec.sort, spec.domain).map { item ->
      item to DryRun(
        CollieCriteriaEngine.evaluate(spec, item, folders, folderId, fullDiagnostics = true),
        (item as? ChatCriteriaItem)?.let { visibility?.hiddenReason(it) }
      )
    }
    val (matchedRows, skippedRows) = evaluated.partition { it.second.visible }
    matchedRows + skippedRows
  }
  var showAllPreview by rememberSaveable { mutableStateOf(false) }
  val visibleEvaluations = if (showAllPreview) evaluations else evaluations.take(INITIAL_PREVIEW_LIMIT)
  val issues = remember(spec) { CriteriaValidator.validate(spec) }
  val fields = remember(spec.domain, availableFields) {
    (availableFields ?: CriteriaField.forDomain(spec.domain)).filter { it.domain == spec.domain }
  }

  Column(modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Text(text = stringResource(R.string.CollieRuleBuilder__rules).asCollieSettingTitle(), style = MaterialTheme.typography.titleMedium)
    Text(text = formatter.summarize(spec), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag(CollieRuleBuilderTestTags.SUMMARY))
    val matched = evaluations.count { it.second.visible }
    Text(
      text = pluralStringResource(
        if (spec.domain == CriteriaDomain.CHAT) R.plurals.CollieRuleBuilder__matches_chats else R.plurals.CollieRuleBuilder__matches_stories,
        items.size,
        matched,
        items.size
      ),
      style = MaterialTheme.typography.labelLarge,
      color = MaterialTheme.colorScheme.primary,
      modifier = Modifier.testTag(CollieRuleBuilderTestTags.MATCH_COUNT)
    )

    if (spec.matchGroups.isEmpty() && spec.alwaysIncludeIds.isEmpty()) {
      Warning(stringResource(R.string.CollieRuleBuilder__no_sets_warning))
    }

    if (state.showMatchModeToggle) {
      MatchModeSegmentedToggle(
        selectedMode = state.matchMode,
        onSelectMode = { onEvent(RuleBuilderEvent.SetMatchMode(it)) }
      )
    }

    val groupCount = spec.matchGroups.size.coerceAtLeast(1)
    for (groupIndex in 0 until groupCount) {
      if (groupIndex > 0) OrPill()
      val conditions = spec.matchGroups.getOrNull(groupIndex)?.conditions.orEmpty()
      key(spec.matchGroups.getOrNull(groupIndex)?.id ?: "draft") {
      val rowKeys = state.groupRowIds.getOrNull(groupIndex).orEmpty()
      RuleCard(
        title = stringResource(R.string.CollieRuleBuilder__match_all),
        modifier = Modifier.testTag(CollieRuleBuilderTestTags.group(groupIndex)),
        onRemove = if (spec.matchGroups.size > 1) ({ onEvent(RuleBuilderEvent.RemoveGroup(groupIndex)) }) else null
      ) {
        conditions.forEachIndexed { conditionIndex, condition -> key(rowKeys.getOrNull(conditionIndex) ?: "fallback-$conditionIndex") {
          ConditionRow(
            condition = condition,
            fields = fields,
            fieldOptions = fieldOptions,
            formatter = formatter,
            areaPicker = areaPicker,
            incomplete = CriteriaValidator.conditionIssue(spec.domain, condition) != null,
            modifier = Modifier.testTag(CollieRuleBuilderTestTags.condition(groupIndex, conditionIndex)),
            onChange = { onEvent(RuleBuilderEvent.UpdateCondition(groupIndex, conditionIndex, it)) },
            onRemove = { onEvent(RuleBuilderEvent.RemoveCondition(groupIndex, conditionIndex)) }
          )
        } }
        if (spec.matchGroups.isNotEmpty() && issues.any { it.code == CriteriaIssueCode.EMPTY_GROUP && it.groupIndex == groupIndex }) {
          Warning(stringResource(R.string.CollieRuleBuilder__empty_set_warning), Modifier.testTag(CollieRuleBuilderTestTags.EMPTY_GROUP_WARNING))
        }
        TextButton(onClick = { onEvent(RuleBuilderEvent.AddCondition(groupIndex)) }, modifier = Modifier.testTag(CollieRuleBuilderTestTags.addCondition(groupIndex))) {
          Text("+ " + stringResource(R.string.CollieRuleBuilder__add_condition))
        }
      }
      }
    }

    OutlinedButton(onClick = { onEvent(RuleBuilderEvent.AddGroup) }, modifier = Modifier.testTag(CollieRuleBuilderTestTags.ADD_GROUP)) {
      Text("+ " + stringResource(R.string.CollieRuleBuilder__or_match_another))
    }

    if (state.exceptionsExpanded || spec.except.isNotEmpty()) {
      val rowKeys = state.exceptionRowIds
      RuleCard(title = stringResource(R.string.CollieRuleBuilder__except_when), modifier = Modifier.testTag(CollieRuleBuilderTestTags.EXCEPT_CARD)) {
        spec.except.forEachIndexed { index, condition -> key(rowKeys.getOrNull(index) ?: "fallback-$index") {
          ConditionRow(
            condition = condition,
            fields = fields,
            fieldOptions = fieldOptions,
            formatter = formatter,
            areaPicker = areaPicker,
            incomplete = CriteriaValidator.conditionIssue(spec.domain, condition) != null,
            modifier = Modifier.testTag(CollieRuleBuilderTestTags.exception(index)),
            onChange = { onEvent(RuleBuilderEvent.UpdateException(index, it)) },
            onRemove = { onEvent(RuleBuilderEvent.RemoveException(index)) }
          )
        } }
        TextButton(onClick = { onEvent(RuleBuilderEvent.AddException) }, modifier = Modifier.testTag(CollieRuleBuilderTestTags.ADD_EXCEPTION)) {
          Text("+ " + stringResource(R.string.CollieRuleBuilder__add_condition))
        }
      }
    } else {
      TextButton(onClick = { onEvent(RuleBuilderEvent.AddException) }, modifier = Modifier.testTag(CollieRuleBuilderTestTags.ADD_EXCEPTION)) {
        Text("+ " + stringResource(R.string.CollieRuleBuilder__add_exception))
      }
    }

    if (showSort) {
      SortSelector(state, onEvent)
    }

    if (evaluations.isNotEmpty()) {
      val inspectedEvaluation = state.inspectedItemId?.let { id -> evaluations.firstOrNull { it.first.id == id } }
      val inspectedInVisibleList = inspectedEvaluation != null && visibleEvaluations.any { it.first.id == inspectedEvaluation.first.id }
      Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
      ) {
        Column(modifier = Modifier.fillMaxWidth()) {
          visibleEvaluations.forEachIndexed { index, (item, dryRun) ->
            key(item.id) {
              if (index > 0) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
              }
              ItemRow(
                item = item,
                label = itemLabel(item),
                matched = dryRun.visible,
                selected = state.inspectedItemId == item.id,
                itemAvatar = itemAvatar,
                modifier = Modifier.testTag(CollieRuleBuilderTestTags.item(item.id)),
                onClick = { onEvent(RuleBuilderEvent.Inspect(if (state.inspectedItemId == item.id) null else item.id)) }
              )
              if (state.inspectedItemId == item.id) {
                WhyInspector(
                  state = state,
                  dryRun = dryRun,
                  formatter = formatter,
                  modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                  onClose = { onEvent(RuleBuilderEvent.Inspect(null)) }
                )
              }
            }
          }

          if (evaluations.size > INITIAL_PREVIEW_LIMIT) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 2.dp),
              contentAlignment = Alignment.Center
            ) {
              TextButton(
                onClick = { showAllPreview = !showAllPreview },
                modifier = Modifier.testTag(CollieRuleBuilderTestTags.PREVIEW_SHOW_ALL)
              ) {
                Text(
                  text = if (showAllPreview) {
                    stringResource(R.string.CollieRuleBuilder__show_fewer_items)
                  } else {
                    stringResource(R.string.CollieRuleBuilder__show_all_items, evaluations.size)
                  }
                )
              }
            }
          }
        }
      }
      if (inspectedEvaluation != null && !inspectedInVisibleList) {
        WhyInspector(
          state = state,
          dryRun = inspectedEvaluation.second,
          formatter = formatter,
          inspectedItemLabel = itemLabel(inspectedEvaluation.first),
          onClose = { onEvent(RuleBuilderEvent.Inspect(null)) }
        )
      }
    }
  }
}

@Composable
private fun MatchModeSegmentedToggle(
  selectedMode: MatchMode,
  onSelectMode: (MatchMode) -> Unit
) {
  SingleChoiceSegmentedButtonRow(
    modifier = Modifier
      .fillMaxWidth()
      .testTag(CollieRuleBuilderTestTags.MATCH_MODE_TOGGLE)
  ) {
    SegmentedButton(
      selected = selectedMode == MatchMode.ALL,
      onClick = { if (selectedMode != MatchMode.ALL) onSelectMode(MatchMode.ALL) },
      shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
      modifier = Modifier.testTag(CollieRuleBuilderTestTags.MATCH_MODE_ALL)
    ) {
      Text(
        text = stringResource(R.string.CollieRuleBuilder__match_all_short),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
      )
    }
    SegmentedButton(
      selected = selectedMode == MatchMode.ANY,
      onClick = { if (selectedMode != MatchMode.ANY) onSelectMode(MatchMode.ANY) },
      shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
      modifier = Modifier.testTag(CollieRuleBuilderTestTags.MATCH_MODE_ANY)
    ) {
      Text(
        text = stringResource(R.string.CollieRuleBuilder__match_any_short),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
      )
    }
  }
}

private data class DryRun(val result: CriteriaEvaluationResult, val hiddenBy: VisibilityReasonCode?) {
  val visible: Boolean get() = result.matched && hiddenBy == null
}

@Composable
private fun RuleCard(title: String, modifier: Modifier = Modifier, onRemove: (() -> Unit)? = null, content: @Composable () -> Unit) {
  Card(
    modifier = modifier.fillMaxWidth(),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
  ) {
    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        if (onRemove != null) {
          TextButton(onClick = onRemove) { Text(stringResource(R.string.CollieRuleBuilder__remove_set)) }
        }
      }
      content()
    }
  }
}

@Composable
private fun OrPill() {
  Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
    Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.testTag(CollieRuleBuilderTestTags.OR_PILL)) {
      Text(
        stringResource(R.string.CollieRuleBuilder__or),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
      )
    }
  }
}

@Composable
private fun Warning(text: String, modifier: Modifier = Modifier) {
  Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = modifier)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConditionRow(
  condition: CriteriaCondition,
  fields: List<CriteriaField>,
  fieldOptions: Map<CriteriaField, List<String>>,
  formatter: CriteriaSummaryFormatter,
  areaPicker: AreaPicker?,
  incomplete: Boolean,
  modifier: Modifier,
  onChange: (CriteriaCondition) -> Unit,
  onRemove: () -> Unit
) {
  val field = condition.knownField
  Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      FlowRow(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Picker(
          label = field?.let { fieldMenuName(it, formatter) } ?: condition.field,
          options = fields,
          optionLabel = { fieldMenuName(it, formatter) },
          onSelect = { if (it != field) onChange(RuleBuilderReducer.conditionFor(it)) }
        )
        if (field != null && field.kind != ValueKind.BOOLEAN) {
          Picker(
            label = condition.knownOperator?.let { operatorLabel(it) } ?: condition.op,
            options = field.operators,
            optionLabel = { operatorLabel(it) },
            onSelect = { onChange(RuleBuilderReducer.withOperator(condition, it)) }
          )
        }
        if (field == CriteriaField.STORY_TAGS) {
          Picker(
            label = formatter.scopeName(condition.scope ?: TagScope.DEFAULT),
            options = TagScope.entries,
            optionLabel = { formatter.scopeName(it) },
            onSelect = { onChange(condition.copy(scope = it)) }
          )
        }
      }
      IconButton(onClick = onRemove) {
        Icon(painterResource(CoreUiR.drawable.symbol_x_24), contentDescription = stringResource(R.string.CollieRuleBuilder__remove_condition))
      }
    }
    if (field != null) {
      key(field, condition.op) { ValueEditor(condition, field, fieldOptions, formatter, areaPicker, onChange) }
    }
    if (incomplete) {
      Warning(stringResource(R.string.CollieRuleBuilder__incomplete_condition))
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ValueEditor(
  condition: CriteriaCondition,
  field: CriteriaField,
  fieldOptions: Map<CriteriaField, List<String>>,
  formatter: CriteriaSummaryFormatter,
  areaPicker: AreaPicker?,
  onChange: (CriteriaCondition) -> Unit
) {
  val op = condition.knownOperator ?: return
  val value = condition.value
  val hasExplicitOptions = fieldOptions.containsKey(field)
  val options = if (hasExplicitOptions) fieldOptions[field].orEmpty() else field.options
  when {
    field.kind == ValueKind.BOOLEAN -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      FilterChip(selected = op == CriteriaOperator.IS_TRUE, onClick = { onChange(condition.copy(op = CriteriaOperator.IS_TRUE.wire, value = CriteriaValue.None)) }, label = { Text(stringResource(R.string.CollieRuleBuilder__yes)) })
      FilterChip(selected = op == CriteriaOperator.IS_FALSE, onClick = { onChange(condition.copy(op = CriteriaOperator.IS_FALSE.wire, value = CriteriaValue.None)) }, label = { Text(stringResource(R.string.CollieRuleBuilder__no)) })
    }

    op == CriteriaOperator.IS_EMPTY || op == CriteriaOperator.IS_NOT_EMPTY -> Unit

    options.isNotEmpty() && (op == CriteriaOperator.IS || op == CriteriaOperator.IS_NOT) -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      options.forEach { option ->
        FilterChip(selected = (value as? CriteriaValue.Text)?.value == option, onClick = { onChange(condition.copy(value = CriteriaValue.Text(option))) }, label = { Text(formatter.valueName(field, option)) })
      }
    }

    (hasExplicitOptions || options.isNotEmpty()) && (op == CriteriaOperator.IS_ANY_OF || op == CriteriaOperator.HAS_ANY || op == CriteriaOperator.HAS_ALL || op == CriteriaOperator.HAS_NONE) -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      val selected = when (value) {
        is CriteriaValue.TextList -> value.values
        is CriteriaValue.Text -> listOf(value.value)
        else -> emptyList()
      }
      (options + selected).distinct().forEach { option ->
        FilterChip(
          selected = option in selected,
          onClick = { onChange(condition.copy(value = CriteriaValue.TextList(if (option in selected) selected - option else selected + option))) },
          label = { Text(formatter.valueName(field, option)) }
        )
      }
    }

    field.kind == ValueKind.NUMBER && op == CriteriaOperator.BETWEEN -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      val range = value as? CriteriaValue.Range ?: CriteriaValue.Range(null, null)
      NumberField(stringResource(R.string.CollieRuleBuilder__min), range.min, Modifier.weight(1f)) { onChange(condition.copy(value = range.copy(min = it))) }
      NumberField(stringResource(R.string.CollieRuleBuilder__max), range.max, Modifier.weight(1f)) { onChange(condition.copy(value = range.copy(max = it))) }
    }

    field.kind == ValueKind.NUMBER -> NumberField(stringResource(R.string.CollieRuleBuilder__value_hint), (value as? CriteriaValue.Number)?.value, Modifier.fillMaxWidth()) {
      onChange(condition.copy(value = if (it == null) CriteriaValue.None else CriteriaValue.Number(it)))
    }

    field.kind == ValueKind.GEO -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
      val area = value as? CriteriaValue.Area
      if (area != null) Text(formatter.describe(condition), style = MaterialTheme.typography.bodySmall)
      if (areaPicker != null) {
        OutlinedButton(onClick = { areaPicker.pick(area) { onChange(condition.copy(value = it)) } }) { Text(stringResource(R.string.CollieRuleBuilder__pick_area)) }
      }
      if (area != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          FilterChip(selected = area.approximateMode == ApproximateMode.INTERSECTS, onClick = { onChange(condition.copy(value = area.copy(approximateMode = ApproximateMode.INTERSECTS))) }, label = { Text(stringResource(R.string.CollieRuleBuilder__area_intersects)) })
          FilterChip(selected = area.approximateMode == ApproximateMode.FULLY_INSIDE, onClick = { onChange(condition.copy(value = area.copy(approximateMode = ApproximateMode.FULLY_INSIDE))) }, label = { Text(stringResource(R.string.CollieRuleBuilder__area_fully_inside)) })
        }
      }
    }

    op == CriteriaOperator.IS || op == CriteriaOperator.IS_NOT || field.kind == ValueKind.TEXT -> {
      FreeTextField(stringResource(R.string.CollieRuleBuilder__value_hint), (value as? CriteriaValue.Text)?.value.orEmpty()) { onChange(condition.copy(value = CriteriaValue.Text(it))) }
    }

    else -> {
      val list = when (value) {
        is CriteriaValue.TextList -> value.values
        is CriteriaValue.Text -> listOf(value.value)
        else -> emptyList()
      }
      FreeTextField(stringResource(R.string.CollieRuleBuilder__values_hint), list.joinToString(", "), normalize = { text -> text.split(',').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ") }) { text ->
        onChange(condition.copy(value = CriteriaValue.TextList(text.split(',').map { it.trim() }.filter { it.isNotEmpty() })))
      }
    }
  }
}

/** Keeps the raw text locally so separators and partial numbers survive recomposition. */
@Composable
private fun FreeTextField(label: String, initial: String, normalize: (String) -> String = { it }, onValue: (String) -> Unit) {
  var text by remember { mutableStateOf(initial) }
  var emitted by remember { mutableStateOf(initial) }
  if (initial != emitted) {
    text = initial
    emitted = initial
  }
  OutlinedTextField(
    value = text,
    onValueChange = { text = it; emitted = normalize(it); onValue(it) },
    label = { Text(label) },
    singleLine = true,
    modifier = Modifier.fillMaxWidth()
  )
}

@Composable
private fun NumberField(label: String, initial: Double?, modifier: Modifier, onValue: (Double?) -> Unit) {
  var text by remember { mutableStateOf(initial?.let { if (it == Math.rint(it)) it.toLong().toString() else it.toString() }.orEmpty()) }
  var emitted by remember { mutableStateOf(initial) }
  if (initial != emitted) {
    text = initial?.let { if (it == Math.rint(it)) it.toLong().toString() else it.toString() }.orEmpty()
    emitted = initial
  }
  OutlinedTextField(
    value = text,
    onValueChange = { text = it; emitted = it.trim().toDoubleOrNull(); onValue(emitted) },
    label = { Text(label) },
    singleLine = true,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    modifier = modifier
  )
}

@Composable
private fun <T> Picker(label: String, options: List<T>, optionLabel: @Composable (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
  var expanded by remember { mutableStateOf(false) }
  Box(modifier = modifier) {
    OutlinedButton(onClick = { expanded = true }) { Text(label) }
    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
      options.forEach { option ->
        DropdownMenuItem(text = { Text(optionLabel(option)) }, onClick = { expanded = false; onSelect(option) })
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SortSelector(state: RuleBuilderState, onEvent: (RuleBuilderEvent) -> Unit) {
  val sort = state.spec.sort
  val keys = SortKey.forDomain(state.spec.domain)
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(stringResource(R.string.CollieRuleBuilder__sort).asCollieSettingTitle(), style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Picker(
        label = sortLabel(sort.knownKey?.takeUnless { it == SortKey.DEFAULT } ?: keys.first()),
        options = keys,
        optionLabel = { sortLabel(it) },
        onSelect = { onEvent(RuleBuilderEvent.SetSort(sort.copy(primary = it.wire, direction = it.naturalDirection))) },
        modifier = Modifier.testTag(CollieRuleBuilderTestTags.SORT_KEY)
      )
      if (sort.knownKey != null && sort.knownKey != SortKey.DEFAULT && sort.knownKey != SortKey.UNREAD_FIRST) {
        Picker(
          label = directionLabel(sort.direction),
          options = SortDirection.entries,
          optionLabel = { directionLabel(it) },
          onSelect = { onEvent(RuleBuilderEvent.SetSort(sort.copy(direction = it))) },
          modifier = Modifier.testTag(CollieRuleBuilderTestTags.SORT_DIRECTION)
        )
      }
    }
    if (state.spec.domain == CriteriaDomain.CHAT) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.CollieRuleBuilder__pinned_first), modifier = Modifier.weight(1f))
        Switch(checked = sort.pinnedFirst, onCheckedChange = { onEvent(RuleBuilderEvent.SetSort(sort.copy(pinnedFirst = it))) })
      }
    }
  }
}

@Composable
private fun ItemRow(
  item: CriteriaItem,
  label: String,
  matched: Boolean,
  selected: Boolean,
  itemAvatar: (@Composable (CriteriaItem) -> Unit)?,
  modifier: Modifier = Modifier,
  onClick: () -> Unit
) {
  Row(
    modifier = modifier
      .fillMaxWidth()
      .background(if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f) else Color.Transparent)
      .clickable(role = Role.Button, onClick = onClick)
      .semantics { this.selected = selected }
      .defaultMinSize(minHeight = 48.dp)
      .padding(horizontal = 12.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    Box(
      modifier = Modifier
        .size(28.dp)
        .clip(CircleShape)
        .semantics { hideFromAccessibility() }
        .testTag(CollieRuleBuilderTestTags.itemAvatar(item.id)),
      contentAlignment = Alignment.Center
    ) {
      if (itemAvatar != null) {
        itemAvatar(item)
      } else {
        Surface(
          modifier = Modifier.fillMaxSize(),
          shape = CircleShape,
          color = MaterialTheme.colorScheme.surfaceContainerHighest
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              painter = painterResource(CoreUiR.drawable.symbol_chat_24),
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.size(16.dp)
            )
          }
        }
      }
    }

    Text(
      text = label,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      style = if (selected) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
      modifier = Modifier.weight(1f)
    )

    Surface(
      shape = CircleShape,
      color = if (matched) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest
    ) {
      Text(
        text = stringResource(if (matched) R.string.CollieRuleBuilder__match else R.string.CollieRuleBuilder__skipped),
        style = MaterialTheme.typography.labelMedium,
        color = if (matched) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier
          .padding(horizontal = 10.dp, vertical = 4.dp)
          .testTag(CollieRuleBuilderTestTags.itemBadge(item.id))
      )
    }
  }
}

@Composable
private fun WhyInspector(
  state: RuleBuilderState,
  dryRun: DryRun,
  formatter: CriteriaSummaryFormatter,
  modifier: Modifier = Modifier,
  inspectedItemLabel: String? = null,
  onClose: () -> Unit
) {
  val spec = state.spec
  val result = dryRun.result
  Card(modifier = modifier.fillMaxWidth().testTag(CollieRuleBuilderTestTags.WHY_INSPECTOR), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text(stringResource(R.string.CollieRuleBuilder__why_title), style = MaterialTheme.typography.titleSmall)
      if (!inspectedItemLabel.isNullOrBlank()) {
        Text(
          text = inspectedItemLabel,
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.primary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
      }
      val decision = when (result.reason) {
        CriteriaReasonCode.ALWAYS_EXCLUDED -> stringResource(R.string.CollieRuleBuilder__reason_always_excluded)
        CriteriaReasonCode.ALWAYS_INCLUDED -> stringResource(R.string.CollieRuleBuilder__reason_always_included)
        CriteriaReasonCode.MATCHED_EXCEPT -> {
          val index = result.exceptIndex ?: 0
          stringResource(R.string.CollieRuleBuilder__reason_except, index + 1, spec.except.getOrNull(index)?.let { formatter.describe(it) }.orEmpty())
        }

        CriteriaReasonCode.MATCHED_GROUP -> stringResource(R.string.CollieRuleBuilder__reason_group, (result.groupIndex ?: 0) + 1)
        CriteriaReasonCode.NO_MATCH_GROUP -> stringResource(R.string.CollieRuleBuilder__reason_no_group)
      }
      Text(decision, style = MaterialTheme.typography.bodyMedium)
      when (dryRun.hiddenBy) {
        VisibilityReasonCode.HIDDEN_READ_IN_UNREAD_ONLY -> Text(stringResource(R.string.CollieRuleBuilder__hidden_unread_only), style = MaterialTheme.typography.bodyMedium)
        VisibilityReasonCode.HIDDEN_MUTED -> Text(stringResource(R.string.CollieRuleBuilder__hidden_muted), style = MaterialTheme.typography.bodyMedium)
        null -> Unit
      }
      if (result.exceptClauses.isNotEmpty()) {
        Text(stringResource(R.string.CollieRuleBuilder__except_when), style = MaterialTheme.typography.labelLarge)
        result.exceptClauses.forEach { clause ->
          val condition = spec.except.getOrNull(clause.index)
          Row(modifier = Modifier.fillMaxWidth().testTag(CollieRuleBuilderTestTags.exceptionClause(clause.index))) {
            Text(condition?.let { formatter.describe(it) } ?: clause.field, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            Text(outcomeLabel(clause.outcome), style = MaterialTheme.typography.labelMedium)
          }
        }
      }
      result.groups.forEach { group ->
        Text(stringResource(R.string.CollieRuleBuilder__set_number, group.index + 1), style = MaterialTheme.typography.labelLarge)
        group.clauses.forEach { clause ->
          val condition = spec.matchGroups.getOrNull(group.index)?.conditions?.getOrNull(clause.index)
          Row(modifier = Modifier.fillMaxWidth().testTag(CollieRuleBuilderTestTags.clause(group.index, clause.index))) {
            Text(condition?.let { formatter.describe(it) } ?: clause.field, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            Text(
              outcomeLabel(clause.outcome),
              style = MaterialTheme.typography.labelMedium,
              color = if (clause.matched) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
      }
      TextButton(onClick = onClose) { Text(stringResource(R.string.CollieRuleBuilder__close)) }
    }
  }
}

@Composable
private fun outcomeLabel(outcome: ClauseOutcome): String = stringResource(
  when (outcome) {
    ClauseOutcome.MATCHED -> R.string.CollieRuleBuilder__clause_true
    ClauseOutcome.NOT_MATCHED -> R.string.CollieRuleBuilder__clause_false
    ClauseOutcome.VALUE_ABSENT -> R.string.CollieRuleBuilder__clause_absent
    ClauseOutcome.UNKNOWN_FIELD, ClauseOutcome.FIELD_NOT_IN_DOMAIN, ClauseOutcome.UNSUPPORTED_OPERATOR -> R.string.CollieRuleBuilder__clause_unsupported
    ClauseOutcome.INVALID_VALUE -> R.string.CollieRuleBuilder__clause_invalid
    ClauseOutcome.FOLDER_CYCLE -> R.string.CollieRuleBuilder__clause_cycle
    ClauseOutcome.UNKNOWN_FOLDER -> R.string.CollieRuleBuilder__clause_unknown_folder
  }
)

@Composable
private fun fieldMenuName(field: CriteriaField, formatter: CriteriaSummaryFormatter): String {
  val name = if (field == CriteriaField.STORY_TAGS) stringResource(R.string.CollieRuleBuilder__field_tags) else formatter.fieldName(field)
  return name.replaceFirstChar { it.titlecase() }
}

@Composable
private fun operatorLabel(op: CriteriaOperator): String = stringResource(
  when (op) {
    CriteriaOperator.HAS_ANY -> R.string.CollieRuleBuilder__op_has_any
    CriteriaOperator.HAS_ALL -> R.string.CollieRuleBuilder__op_has_all
    CriteriaOperator.HAS_NONE -> R.string.CollieRuleBuilder__op_has_none
    CriteriaOperator.IS_EMPTY -> R.string.CollieRuleBuilder__op_is_empty
    CriteriaOperator.IS_NOT_EMPTY -> R.string.CollieRuleBuilder__op_is_not_empty
    CriteriaOperator.IS -> R.string.CollieRuleBuilder__op_is
    CriteriaOperator.IS_NOT -> R.string.CollieRuleBuilder__op_is_not
    CriteriaOperator.IS_ANY_OF -> R.string.CollieRuleBuilder__op_is_any_of
    CriteriaOperator.GTE -> R.string.CollieRuleBuilder__op_gte
    CriteriaOperator.LTE -> R.string.CollieRuleBuilder__op_lte
    CriteriaOperator.BETWEEN -> R.string.CollieRuleBuilder__op_between
    CriteriaOperator.EQ -> R.string.CollieRuleBuilder__op_eq
    CriteriaOperator.IS_TRUE -> R.string.CollieRuleBuilder__yes
    CriteriaOperator.IS_FALSE -> R.string.CollieRuleBuilder__no
    CriteriaOperator.WITHIN_AREA -> R.string.CollieRuleBuilder__op_within_area
    CriteriaOperator.OUTSIDE_AREA -> R.string.CollieRuleBuilder__op_outside_area
    CriteriaOperator.CONTAINS -> R.string.CollieRuleBuilder__op_contains
    CriteriaOperator.NOT_CONTAINS -> R.string.CollieRuleBuilder__op_not_contains
  }
)

@Composable
private fun sortLabel(key: SortKey): String = stringResource(
  when (key) {
    SortKey.DEFAULT, SortKey.LAST_ACTIVITY -> R.string.CollieRuleBuilder__sort_last_activity
    SortKey.UNREAD_FIRST -> R.string.CollieRuleBuilder__sort_unread_first
    SortKey.ALPHABETICAL -> R.string.CollieRuleBuilder__sort_alphabetical
    SortKey.GROUP_SIZE -> R.string.CollieRuleBuilder__sort_group_size
    SortKey.NEWEST -> R.string.CollieRuleBuilder__sort_newest
    SortKey.SOONEST_EXPIRING -> R.string.CollieRuleBuilder__sort_soonest_expiring
    SortKey.MOST_FRIENDS_SHARED -> R.string.CollieRuleBuilder__sort_most_friends_shared
    SortKey.NEAREST_TO_AREA -> R.string.CollieRuleBuilder__sort_nearest_to_area
  }
)

@Composable
private fun directionLabel(direction: SortDirection): String =
  stringResource(if (direction == SortDirection.ASC) R.string.CollieRuleBuilder__ascending else R.string.CollieRuleBuilder__descending)
