/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.collie.criteria.ui

import org.thoughtcrime.securesms.collie.criteria.ChatType
import org.thoughtcrime.securesms.collie.criteria.CollieCriteriaSpec
import org.thoughtcrime.securesms.collie.criteria.CriteriaCondition
import org.thoughtcrime.securesms.collie.criteria.CriteriaDomain
import org.thoughtcrime.securesms.collie.criteria.CriteriaField
import org.thoughtcrime.securesms.collie.criteria.CriteriaOperator
import org.thoughtcrime.securesms.collie.criteria.CriteriaValue
import org.thoughtcrime.securesms.collie.criteria.MatchGroup
import org.thoughtcrime.securesms.collie.criteria.SortSpec
import org.thoughtcrime.securesms.collie.criteria.TagScope
import java.util.UUID

/** How top-level conditions combine when groups are flat enough to toggle directly. */
enum class MatchMode {
  ALL,
  ANY
}

/** Everything [CollieRuleBuilder] shows. Construct a new state when replacing the whole spec. */
data class RuleBuilderState(
  val spec: CollieCriteriaSpec,
  val exceptionsExpanded: Boolean = spec.except.isNotEmpty(),
  val inspectedItemId: String? = null,
  val groupRowIds: List<List<String>> = spec.matchGroups.map { group -> group.conditions.map { newRowId() } },
  val exceptionRowIds: List<String> = spec.except.map { newRowId() }
) {
  val canChangeMatchMode: Boolean
    get() = spec.matchGroups.size <= 1 || spec.matchGroups.all { it.conditions.size == 1 }

  val totalConditions: Int
    get() = spec.matchGroups.sumOf { it.conditions.size }

  val showMatchModeToggle: Boolean
    get() = canChangeMatchMode && totalConditions > 1

  val matchMode: MatchMode
    get() = if (canChangeMatchMode && spec.matchGroups.size > 1) MatchMode.ANY else MatchMode.ALL
}

private fun newRowId(): String = UUID.randomUUID().toString()

sealed interface RuleBuilderEvent {
  /** Adds a condition to group [groupIndex], creating the first group when there is none. */
  data class AddCondition(val groupIndex: Int) : RuleBuilderEvent
  data class UpdateCondition(val groupIndex: Int, val conditionIndex: Int, val condition: CriteriaCondition) : RuleBuilderEvent
  data class RemoveCondition(val groupIndex: Int, val conditionIndex: Int) : RuleBuilderEvent
  data object AddGroup : RuleBuilderEvent
  data class RemoveGroup(val groupIndex: Int) : RuleBuilderEvent
  data class SetMatchMode(val mode: MatchMode) : RuleBuilderEvent
  data object AddException : RuleBuilderEvent
  data class UpdateException(val index: Int, val condition: CriteriaCondition) : RuleBuilderEvent
  data class RemoveException(val index: Int) : RuleBuilderEvent
  data class SetSort(val sort: SortSpec) : RuleBuilderEvent

  /** Opens the "Why?" inspector for an item, or closes it with null. */
  data class Inspect(val itemId: String?) : RuleBuilderEvent
}

object RuleBuilderReducer {

  fun reduce(state: RuleBuilderState, event: RuleBuilderEvent): RuleBuilderState {
    val spec = state.spec
    return when (event) {
      is RuleBuilderEvent.AddCondition -> {
        val groups = spec.matchGroups.ifEmpty { listOf(MatchGroup(nextGroupId(spec))) }
        val ids = state.groupRowIds.ifEmpty { listOf(emptyList()) }
        state.copy(spec = spec.copy(matchGroups = groups.updated(event.groupIndex) { it.copy(conditions = it.conditions + defaultCondition(spec.domain)) }), groupRowIds = ids.updated(event.groupIndex) { it + newRowId() })
      }

      is RuleBuilderEvent.UpdateCondition -> state.copy(
        spec = spec.copy(matchGroups = spec.matchGroups.updated(event.groupIndex) { it.copy(conditions = it.conditions.replaced(event.conditionIndex, event.condition)) })
      )

      is RuleBuilderEvent.RemoveCondition -> state.copy(
        spec = spec.copy(matchGroups = spec.matchGroups.updated(event.groupIndex) { it.copy(conditions = it.conditions.removed(event.conditionIndex)) }),
        groupRowIds = state.groupRowIds.updated(event.groupIndex) { it.removed(event.conditionIndex) }
      )

      RuleBuilderEvent.AddGroup -> {
        val existing = spec.matchGroups.ifEmpty { return state.copy(spec = spec.copy(matchGroups = listOf(MatchGroup(nextGroupId(spec), listOf(defaultCondition(spec.domain))))), groupRowIds = listOf(listOf(newRowId()))) }
        val withIds = spec.copy(matchGroups = existing)
        state.copy(spec = withIds.copy(matchGroups = existing + MatchGroup(nextGroupId(withIds), listOf(defaultCondition(spec.domain)))), groupRowIds = state.groupRowIds + listOf(listOf(newRowId())))
      }

      is RuleBuilderEvent.RemoveGroup -> state.copy(spec = spec.copy(matchGroups = spec.matchGroups.removed(event.groupIndex)), groupRowIds = state.groupRowIds.removed(event.groupIndex))
      is RuleBuilderEvent.SetMatchMode -> applyMatchMode(state, event.mode)
      RuleBuilderEvent.AddException -> state.copy(exceptionsExpanded = true, spec = spec.copy(except = spec.except + defaultCondition(spec.domain)), exceptionRowIds = state.exceptionRowIds + newRowId())
      is RuleBuilderEvent.UpdateException -> state.copy(spec = spec.copy(except = spec.except.replaced(event.index, event.condition)))
      is RuleBuilderEvent.RemoveException -> state.copy(spec = spec.copy(except = spec.except.removed(event.index)), exceptionRowIds = state.exceptionRowIds.removed(event.index))
      is RuleBuilderEvent.SetSort -> state.copy(spec = spec.copy(sort = event.sort))
      is RuleBuilderEvent.Inspect -> state.copy(inspectedItemId = event.itemId)
    }
  }

  private fun applyMatchMode(state: RuleBuilderState, mode: MatchMode): RuleBuilderState {
    if (!state.canChangeMatchMode || state.matchMode == mode) return state
    val spec = state.spec
    if (spec.matchGroups.isEmpty()) return state
    val flatPairs = spec.matchGroups.flatMapIndexed { groupIndex, group ->
      val rowIds = state.groupRowIds.getOrNull(groupIndex).orEmpty()
      group.conditions.mapIndexed { condIndex, condition ->
        condition to (rowIds.getOrNull(condIndex) ?: newRowId())
      }
    }
    return when (mode) {
      MatchMode.ALL -> {
        val firstGroup = spec.matchGroups.first()
        state.copy(
          spec = spec.copy(matchGroups = listOf(firstGroup.copy(conditions = flatPairs.map { it.first }))),
          groupRowIds = listOf(flatPairs.map { it.second })
        )
      }

      MatchMode.ANY -> {
        if (flatPairs.isEmpty()) return state
        val usedIds = HashSet<String>(flatPairs.size)
        val groups = flatPairs.mapIndexed { index, (condition, _) ->
          val candidate = spec.matchGroups.getOrNull(index)?.id?.takeIf { it.isNotBlank() && it !in usedIds }
          val id = candidate ?: generateSequence(1) { it + 1 }.map { "group-$it" }.first { it !in usedIds }
          usedIds += id
          MatchGroup(id = id, conditions = listOf(condition))
        }
        state.copy(
          spec = spec.copy(matchGroups = groups),
          groupRowIds = flatPairs.map { listOf(it.second) }
        )
      }
    }
  }

  fun defaultCondition(domain: CriteriaDomain): CriteriaCondition = when (domain) {
    CriteriaDomain.CHAT -> CriteriaCondition(CriteriaField.CHAT_TYPE, CriteriaOperator.IS, CriteriaValue.Text(ChatType.GROUP))
    CriteriaDomain.STORY -> CriteriaCondition(CriteriaField.STORY_TAGS, CriteriaOperator.HAS_ANY, CriteriaValue.TextList(emptyList()), TagScope.DEFAULT)
  }

  /** A fresh condition for [field] using its first operator. */
  fun conditionFor(field: CriteriaField): CriteriaCondition {
    val op = field.operators.first()
    return CriteriaCondition(field, op, defaultValue(field, op, CriteriaValue.None), if (field == CriteriaField.STORY_TAGS) TagScope.DEFAULT else null)
  }

  /** [condition] with operator [op], keeping the value when its shape still fits. */
  fun withOperator(condition: CriteriaCondition, op: CriteriaOperator): CriteriaCondition {
    val field = condition.knownField ?: return condition.copy(op = op.wire)
    return condition.copy(op = op.wire, value = defaultValue(field, op, condition.value))
  }

  internal fun defaultValue(field: CriteriaField, op: CriteriaOperator, previous: CriteriaValue): CriteriaValue = when (op) {
    CriteriaOperator.IS_EMPTY, CriteriaOperator.IS_NOT_EMPTY, CriteriaOperator.IS_TRUE, CriteriaOperator.IS_FALSE -> CriteriaValue.None
    CriteriaOperator.HAS_ANY, CriteriaOperator.HAS_ALL, CriteriaOperator.HAS_NONE, CriteriaOperator.IS_ANY_OF -> when (previous) {
      is CriteriaValue.TextList -> previous
      is CriteriaValue.Text -> CriteriaValue.TextList(listOf(previous.value).filter { it.isNotEmpty() })
      else -> CriteriaValue.TextList(emptyList())
    }

    CriteriaOperator.IS, CriteriaOperator.IS_NOT -> when (previous) {
      is CriteriaValue.Text -> previous
      is CriteriaValue.TextList -> CriteriaValue.Text(previous.values.firstOrNull() ?: field.options.firstOrNull().orEmpty())
      else -> CriteriaValue.Text(field.options.firstOrNull().orEmpty())
    }

    CriteriaOperator.CONTAINS, CriteriaOperator.NOT_CONTAINS -> previous as? CriteriaValue.Text ?: CriteriaValue.Text("")
    CriteriaOperator.GTE, CriteriaOperator.LTE, CriteriaOperator.EQ -> when (previous) {
      is CriteriaValue.Number -> previous
      is CriteriaValue.Range -> CriteriaValue.Number(previous.min ?: previous.max ?: DEFAULT_NUMBER)
      else -> CriteriaValue.Number(DEFAULT_NUMBER)
    }

    CriteriaOperator.BETWEEN -> when (previous) {
      is CriteriaValue.Range -> previous
      is CriteriaValue.Number -> CriteriaValue.Range(previous.value, null)
      else -> CriteriaValue.Range(DEFAULT_NUMBER, null)
    }

    CriteriaOperator.WITHIN_AREA, CriteriaOperator.OUTSIDE_AREA -> previous as? CriteriaValue.Area ?: CriteriaValue.None
  }

  private fun nextGroupId(spec: CollieCriteriaSpec): String {
    val used = spec.matchGroups.map { it.id }.toSet()
    return generateSequence(1) { it + 1 }.map { "group-$it" }.first { it !in used }
  }

  private fun <T> List<T>.updated(index: Int, transform: (T) -> T): List<T> = mapIndexed { i, v -> if (i == index) transform(v) else v }
  private fun <T> List<T>.replaced(index: Int, value: T): List<T> = mapIndexed { i, v -> if (i == index) value else v }
  private fun <T> List<T>.removed(index: Int): List<T> = filterIndexed { i, _ -> i != index }

  private const val DEFAULT_NUMBER = 2.0
}
