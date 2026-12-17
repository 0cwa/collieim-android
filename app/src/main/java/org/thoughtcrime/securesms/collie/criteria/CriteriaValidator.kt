/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.collie.criteria

enum class CriteriaIssueCode {
  /** No groups: only always-included items can match. */
  NO_MATCH_GROUPS,

  /** A group without conditions matches every item. */
  EMPTY_GROUP,
  DUPLICATE_GROUP_ID,
  UNKNOWN_FIELD,
  FIELD_NOT_IN_DOMAIN,
  UNSUPPORTED_OPERATOR,
  INVALID_VALUE,
  SCOPE_ON_NON_TAG_FIELD
}

/** [groupIndex] is null for an `except` condition. */
data class CriteriaIssue(
  val code: CriteriaIssueCode,
  val groupIndex: Int? = null,
  val conditionIndex: Int? = null
)

/** Flags rules that save fine but probably do not do what the user meant. */
object CriteriaValidator {

  fun validate(spec: CollieCriteriaSpec): List<CriteriaIssue> = buildList {
    if (spec.matchGroups.isEmpty()) add(CriteriaIssue(CriteriaIssueCode.NO_MATCH_GROUPS))
    val seen = HashSet<String>()
    spec.matchGroups.forEachIndexed { g, group ->
      if (!seen.add(group.id)) add(CriteriaIssue(CriteriaIssueCode.DUPLICATE_GROUP_ID, g))
      if (group.conditions.isEmpty()) add(CriteriaIssue(CriteriaIssueCode.EMPTY_GROUP, g))
      group.conditions.forEachIndexed { c, condition -> conditionIssue(spec.domain, condition)?.let { add(CriteriaIssue(it, g, c)) } }
    }
    spec.except.forEachIndexed { c, condition -> conditionIssue(spec.domain, condition)?.let { add(CriteriaIssue(it, null, c)) } }
  }

  fun conditionIssue(domain: CriteriaDomain, condition: CriteriaCondition): CriteriaIssueCode? {
    val field = condition.knownField ?: return CriteriaIssueCode.UNKNOWN_FIELD
    if (field.domain != domain) return CriteriaIssueCode.FIELD_NOT_IN_DOMAIN
    val op = condition.knownOperator ?: return CriteriaIssueCode.UNSUPPORTED_OPERATOR
    if (op !in field.operators) return CriteriaIssueCode.UNSUPPORTED_OPERATOR
    if (condition.scope != null && field != CriteriaField.STORY_TAGS) return CriteriaIssueCode.SCOPE_ON_NON_TAG_FIELD
    if (!CollieCriteriaEngine.isValueValid(op, condition.value)) return CriteriaIssueCode.INVALID_VALUE
    if (op in LIST_OPERATORS && (condition.value as? CriteriaValue.TextList)?.values?.isEmpty() == true) return CriteriaIssueCode.INVALID_VALUE
    return null
  }

  private val LIST_OPERATORS = setOf(CriteriaOperator.HAS_ANY, CriteriaOperator.HAS_ALL, CriteriaOperator.HAS_NONE, CriteriaOperator.IS_ANY_OF)
}
