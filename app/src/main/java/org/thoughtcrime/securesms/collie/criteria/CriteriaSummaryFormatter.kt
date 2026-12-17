/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.collie.criteria

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import org.thoughtcrime.securesms.R

/** String lookup so the formatter stays testable and separate from the evaluation codes. */
interface CriteriaStrings {
  fun get(@StringRes id: Int, vararg args: Any): String
  fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): String

  companion object {
    fun from(context: Context): CriteriaStrings = object : CriteriaStrings {
      override fun get(id: Int, vararg args: Any): String = context.getString(id, *args)
      override fun plural(id: Int, count: Int, vararg args: Any): String = context.resources.getQuantityString(id, count, *args)
    }
  }
}

/**
 * Builds the one-sentence plain-English description of a rule.
 *
 * @param valueLabel names free values such as ACIs, group ids or folder ids; enum values of
 *   known fields are translated here.
 */
class CriteriaSummaryFormatter(
  private val strings: CriteriaStrings,
  private val valueLabel: (CriteriaField, String) -> String = { _, value -> value }
) {

  fun summarize(spec: CollieCriteriaSpec): String {
    val chats = spec.domain == CriteriaDomain.CHAT
    var text = when {
      spec.matchGroups.isEmpty() -> strings.get(if (chats) R.string.CollieCriteria__summary_no_chats else R.string.CollieCriteria__summary_no_stories)
      spec.matchGroups.any { it.conditions.isEmpty() } -> strings.get(if (chats) R.string.CollieCriteria__summary_all_chats else R.string.CollieCriteria__summary_all_stories)
      else -> {
        val groups = spec.matchGroups.map { group -> group.conditions.map { describe(it) }.reduce { a, b -> strings.get(R.string.CollieCriteria__summary_and, a, b) } }
        val body = groups.reduce { a, b -> strings.get(R.string.CollieCriteria__summary_or, a, b) }
        strings.get(if (chats) R.string.CollieCriteria__summary_chats_where else R.string.CollieCriteria__summary_stories_where, body)
      }
    }

    if (spec.except.isNotEmpty()) {
      val exceptions = spec.except.map { describe(it) }.reduce { a, b -> strings.get(R.string.CollieCriteria__summary_or_short, a, b) }
      text = strings.get(R.string.CollieCriteria__summary_except, text, exceptions)
    }
    if (spec.alwaysIncludeIds.isNotEmpty()) {
      text = strings.plural(R.plurals.CollieCriteria__summary_plus_included, spec.alwaysIncludeIds.size, text, spec.alwaysIncludeIds.size)
    }
    if (spec.alwaysExcludeIds.isNotEmpty()) {
      text = strings.plural(R.plurals.CollieCriteria__summary_minus_excluded, spec.alwaysExcludeIds.size, text, spec.alwaysExcludeIds.size)
    }
    return strings.get(R.string.CollieCriteria__summary_sentence, text)
  }

  /** One condition as a clause, e.g. "group size is between 2 and 6". */
  fun describe(condition: CriteriaCondition): String {
    val field = condition.knownField
    val op = condition.knownOperator
    if (field == null || op == null || op !in field.operators || !CollieCriteriaEngine.isValueValid(op, condition.value)) {
      return strings.get(R.string.CollieCriteria__unsupported_condition)
    }
    val subject = subject(field, condition.scope)
    val value = condition.value

    return when (op) {
      CriteriaOperator.HAS_ANY -> strings.get(R.string.CollieCriteria__op_has_any, subject, list(field, value))
      CriteriaOperator.HAS_ALL -> strings.get(R.string.CollieCriteria__op_has_all, subject, list(field, value))
      CriteriaOperator.HAS_NONE -> strings.get(R.string.CollieCriteria__op_has_none, subject, list(field, value))
      CriteriaOperator.IS_EMPTY -> strings.get(R.string.CollieCriteria__op_is_empty, subject)
      CriteriaOperator.IS_NOT_EMPTY -> strings.get(R.string.CollieCriteria__op_is_not_empty, subject)
      CriteriaOperator.IS -> strings.get(R.string.CollieCriteria__op_is, subject, list(field, value))
      CriteriaOperator.IS_NOT -> strings.get(R.string.CollieCriteria__op_is_not, subject, list(field, value))
      CriteriaOperator.IS_ANY_OF -> strings.get(R.string.CollieCriteria__op_is_any_of, subject, list(field, value))
      CriteriaOperator.GTE -> strings.get(R.string.CollieCriteria__op_gte, subject, number((value as CriteriaValue.Number).value))
      CriteriaOperator.LTE -> strings.get(R.string.CollieCriteria__op_lte, subject, number((value as CriteriaValue.Number).value))
      CriteriaOperator.EQ -> strings.get(R.string.CollieCriteria__op_eq, subject, number((value as CriteriaValue.Number).value))
      CriteriaOperator.BETWEEN -> {
        val range = value as CriteriaValue.Range
        when {
          range.min != null && range.max != null -> strings.get(R.string.CollieCriteria__op_between, subject, number(range.min), number(range.max))
          range.min != null -> strings.get(R.string.CollieCriteria__op_gte, subject, number(range.min))
          else -> strings.get(R.string.CollieCriteria__op_lte, subject, number(range.max!!))
        }
      }

      CriteriaOperator.IS_TRUE, CriteriaOperator.IS_FALSE -> strings.get(booleanPhrase(field, op == CriteriaOperator.IS_TRUE))
      CriteriaOperator.WITHIN_AREA, CriteriaOperator.OUTSIDE_AREA -> {
        val area = value as CriteriaValue.Area
        val fully = area.approximateMode == ApproximateMode.FULLY_INSIDE
        val res = when {
          op == CriteriaOperator.WITHIN_AREA && fully -> R.string.CollieCriteria__op_within_area_fully
          op == CriteriaOperator.WITHIN_AREA -> R.string.CollieCriteria__op_within_area
          fully -> R.string.CollieCriteria__op_outside_area_fully
          else -> R.string.CollieCriteria__op_outside_area
        }
        strings.get(res, distance(area.radiusMeters), strings.get(R.string.CollieCriteria__coordinates, coordinate(area.lat), coordinate(area.lng)))
      }

      CriteriaOperator.CONTAINS -> strings.get(R.string.CollieCriteria__op_contains, subject, (value as CriteriaValue.Text).value)
      CriteriaOperator.NOT_CONTAINS -> strings.get(R.string.CollieCriteria__op_not_contains, subject, (value as CriteriaValue.Text).value)
    }
  }

  fun fieldName(field: CriteriaField, scope: TagScope? = null): String = subject(field, scope)

  fun valueName(field: CriteriaField, value: String): String = enumLabel(field, value)?.let { strings.get(it) } ?: valueLabel(field, value)

  fun scopeName(scope: TagScope): String = strings.get(scopeRes(scope))

  private fun subject(field: CriteriaField, scope: TagScope?): String = strings.get(
    when (field) {
      CriteriaField.CHAT_TYPE -> R.string.CollieCriteria__field_chat_type
      CriteriaField.CHAT_GROUP_MEMBER_COUNT -> R.string.CollieCriteria__field_group_size
      CriteriaField.CHAT_IS_UNREAD -> R.string.CollieCriteria__field_unread
      CriteriaField.CHAT_HAS_UNREAD_MENTION -> R.string.CollieCriteria__field_unread_mention
      CriteriaField.CHAT_IS_MUTED -> R.string.CollieCriteria__field_muted
      CriteriaField.CHAT_IS_PINNED -> R.string.CollieCriteria__field_pinned
      CriteriaField.CHAT_IS_IN_CONTACTS -> R.string.CollieCriteria__field_in_contacts
      CriteriaField.CHAT_HAS_DISAPPEARING_TIMER -> R.string.CollieCriteria__field_disappearing
      CriteriaField.CHAT_IN_FOLDER -> R.string.CollieCriteria__field_folders
      CriteriaField.CHAT_TITLE -> R.string.CollieCriteria__field_chat_name
      CriteriaField.STORY_SOURCE_CONTEXT_TYPE -> R.string.CollieCriteria__field_source
      CriteriaField.STORY_IMMEDIATE_SENDER -> R.string.CollieCriteria__field_sender
      CriteriaField.STORY_SOURCE_GROUP -> R.string.CollieCriteria__field_source_group
      CriteriaField.STORY_SENDER_IN_DISTRIBUTION_LIST -> R.string.CollieCriteria__field_sender_lists
      CriteriaField.STORY_ORIGIN_TYPE -> R.string.CollieCriteria__field_origin
      CriteriaField.STORY_HOP_COUNT -> R.string.CollieCriteria__field_hop_count
      CriteriaField.STORY_CORROBORATING_FRIEND_COUNT -> R.string.CollieCriteria__field_friends_shared
      CriteriaField.STORY_TAGS -> scopeRes(scope ?: TagScope.DEFAULT)
      CriteriaField.STORY_SHARING_PREFERENCE -> R.string.CollieCriteria__field_sharing_preference
      CriteriaField.STORY_HAS_COLLIE_METADATA -> R.string.CollieCriteria__field_collie_details
      CriteriaField.STORY_HAS_LOCATION -> R.string.CollieCriteria__field_has_location
      CriteriaField.STORY_LOCATION_PRECISION -> R.string.CollieCriteria__field_location_precision
      CriteriaField.STORY_HAS_DIRECTION_ARROW -> R.string.CollieCriteria__field_direction_arrow
      CriteriaField.STORY_GEO_AREA -> R.string.CollieCriteria__field_location
      CriteriaField.STORY_FORMAT -> R.string.CollieCriteria__field_format
      CriteriaField.STORY_TEXT -> R.string.CollieCriteria__field_text
      CriteriaField.STORY_REMAINING_HOURS -> R.string.CollieCriteria__field_hours_left
    }
  )

  private fun scopeRes(scope: TagScope): Int = when (scope) {
    TagScope.ORIGINAL_ONLY -> R.string.CollieCriteria__scope_original_only
    TagScope.ORIGINAL_AND_SENDER -> R.string.CollieCriteria__scope_original_and_sender
    TagScope.ALL_SHARED -> R.string.CollieCriteria__scope_all_shared
    TagScope.PRIVATE_ONLY -> R.string.CollieCriteria__scope_private_only
  }

  private fun booleanPhrase(field: CriteriaField, value: Boolean): Int = when (field) {
    CriteriaField.CHAT_IS_UNREAD -> if (value) R.string.CollieCriteria__bool_unread_true else R.string.CollieCriteria__bool_unread_false
    CriteriaField.CHAT_HAS_UNREAD_MENTION -> if (value) R.string.CollieCriteria__bool_mention_true else R.string.CollieCriteria__bool_mention_false
    CriteriaField.CHAT_IS_MUTED -> if (value) R.string.CollieCriteria__bool_muted_true else R.string.CollieCriteria__bool_muted_false
    CriteriaField.CHAT_IS_PINNED -> if (value) R.string.CollieCriteria__bool_pinned_true else R.string.CollieCriteria__bool_pinned_false
    CriteriaField.CHAT_IS_IN_CONTACTS -> if (value) R.string.CollieCriteria__bool_contacts_true else R.string.CollieCriteria__bool_contacts_false
    CriteriaField.CHAT_HAS_DISAPPEARING_TIMER -> if (value) R.string.CollieCriteria__bool_disappearing_true else R.string.CollieCriteria__bool_disappearing_false
    CriteriaField.STORY_HAS_COLLIE_METADATA -> if (value) R.string.CollieCriteria__bool_collie_true else R.string.CollieCriteria__bool_collie_false
    CriteriaField.STORY_HAS_LOCATION -> if (value) R.string.CollieCriteria__bool_location_true else R.string.CollieCriteria__bool_location_false
    CriteriaField.STORY_HAS_DIRECTION_ARROW -> if (value) R.string.CollieCriteria__bool_arrow_true else R.string.CollieCriteria__bool_arrow_false
    else -> R.string.CollieCriteria__unsupported_condition
  }

  private fun enumLabel(field: CriteriaField, value: String): Int? = when (field) {
    CriteriaField.CHAT_TYPE -> when (value) {
      ChatType.DIRECT -> R.string.CollieCriteria__value_direct
      ChatType.GROUP -> R.string.CollieCriteria__value_group
      ChatType.NOTE_TO_SELF -> R.string.CollieCriteria__value_note_to_self
      else -> null
    }

    CriteriaField.STORY_SOURCE_CONTEXT_TYPE -> when (value) {
      "direct_friend" -> R.string.CollieCriteria__value_direct_friend
      "group" -> R.string.CollieCriteria__value_source_group
      else -> null
    }

    CriteriaField.STORY_ORIGIN_TYPE -> when (value) {
      "original" -> R.string.CollieCriteria__value_original
      "repost" -> R.string.CollieCriteria__value_repost
      else -> null
    }

    CriteriaField.STORY_SHARING_PREFERENCE -> when (value) {
      "allow" -> R.string.CollieCriteria__value_allow
      "unspecified" -> R.string.CollieCriteria__value_unspecified
      "request_not_to" -> R.string.CollieCriteria__value_request_not_to
      else -> null
    }

    CriteriaField.STORY_LOCATION_PRECISION -> when (value) {
      "exact" -> R.string.CollieCriteria__value_exact
      "approximate" -> R.string.CollieCriteria__value_approximate
      else -> null
    }

    CriteriaField.STORY_FORMAT -> when (value) {
      "photo" -> R.string.CollieCriteria__value_photo
      "video" -> R.string.CollieCriteria__value_video
      "text" -> R.string.CollieCriteria__value_text
      else -> null
    }

    else -> null
  }

  private fun list(field: CriteriaField, value: CriteriaValue): String {
    val values = when (value) {
      is CriteriaValue.TextList -> value.values
      is CriteriaValue.Text -> listOf(value.value)
      else -> emptyList()
    }
    return values.joinToString(strings.get(R.string.CollieCriteria__list_separator)) { valueName(field, it) }
  }

  private fun number(value: Double): String =
    if (value == Math.rint(value) && kotlin.math.abs(value) < 1e15) value.toLong().toString() else "%.2f".format(java.util.Locale.ROOT, value).trimEnd('0').trimEnd('.')

  private fun coordinate(value: Double): String = "%.4f".format(java.util.Locale.ROOT, value)

  private fun distance(meters: Double): String =
    if (meters < 1000) strings.get(R.string.CollieCriteria__distance_meters, number(meters)) else strings.get(R.string.CollieCriteria__distance_km, number(meters / 1000.0))
}
