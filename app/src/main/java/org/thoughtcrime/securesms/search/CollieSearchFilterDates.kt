/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.search

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Pure date-conversion, preset, validation, and chip-formatting logic for Collie message search
 * filters. All timezone, clock, locale, and pattern lookups are injectable so JVM unit tests can
 * exercise edge cases without Robolectric.
 */
object CollieSearchFilterDates {

  const val QUICK_PRESET_LAST_7_DAYS: Int = 7
  const val QUICK_PRESET_LAST_30_DAYS: Int = 30

  /**
   * Converts a local epoch millisecond timestamp into the UTC midnight epoch millisecond value
   * expected by MaterialDatePicker for the same local calendar date.
   */
  fun localTimestampToUtcMidnight(
    localMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault()
  ): Long {
    val localDate = Instant.ofEpochMilli(localMillis).atZone(zoneId).toLocalDate()
    return localDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
  }

  /**
   * Converts a MaterialDatePicker UTC midnight selection into the inclusive start-of-day
   * epoch millisecond timestamp in [zoneId].
   */
  fun utcMidnightToLocalStartMillis(
    utcMidnightMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault()
  ): Long {
    val localDate = Instant.ofEpochMilli(utcMidnightMillis).atZone(ZoneOffset.UTC).toLocalDate()
    return localDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
  }

  /**
   * Converts a MaterialDatePicker UTC midnight selection into the inclusive end-of-day
   * epoch millisecond timestamp (23:59:59.999 local) in [zoneId], remaining DST-safe across
   * 23-hour and 25-hour calendar days.
   */
  fun utcMidnightToLocalEndMillis(
    utcMidnightMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault()
  ): Long {
    val localDate = Instant.ofEpochMilli(utcMidnightMillis).atZone(ZoneOffset.UTC).toLocalDate()
    return localDate.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli() - 1L
  }

  /**
   * Computes an inclusive `[startMillis, endMillis]` range spanning [days] calendar days ending
   * at the end of [today] (inclusive of today: `days - 1` days back through 23:59:59.999 today).
   */
  fun computeQuickDateRange(
    days: Int,
    today: LocalDate? = null,
    zoneId: ZoneId = ZoneId.systemDefault()
  ): Pair<Long, Long> {
    require(days >= 1) { "days must be >= 1, was $days" }
    val resolvedToday = today ?: LocalDate.now(zoneId)
    val startDay = resolvedToday.minusDays((days - 1).toLong())
    val startMillis = startDay.atStartOfDay(zoneId).toInstant().toEpochMilli()
    val endMillis = resolvedToday.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli() - 1L
    return startMillis to endMillis
  }

  /**
   * Returns true when [startDate] and [endDate] both exist, form a valid range, and match the
   * calendar-day bounds of the inclusive quick preset for [days] ending on [today].
   */
  fun isMatchingQuickDateRange(
    startDate: Long?,
    endDate: Long?,
    days: Int,
    today: LocalDate? = null,
    zoneId: ZoneId = ZoneId.systemDefault()
  ): Boolean {
    if (startDate == null || endDate == null || days < 1) {
      return false
    }
    if (startDate > endDate) {
      return false
    }
    val resolvedToday = today ?: LocalDate.now(zoneId)
    val expectedStart = resolvedToday.minusDays((days - 1).toLong())
    val actualStart = Instant.ofEpochMilli(startDate).atZone(zoneId).toLocalDate()
    val actualEnd = Instant.ofEpochMilli(endDate).atZone(zoneId).toLocalDate()
    return actualStart == expectedStart && actualEnd == resolvedToday
  }

  /**
   * Returns true when both bounds are present and the start date falls after the end date
   * (by raw timestamp or local calendar day).
   */
  fun isDateRangeInvalid(
    startDate: Long?,
    endDate: Long?,
    zoneId: ZoneId = ZoneId.systemDefault()
  ): Boolean {
    if (startDate == null || endDate == null) {
      return false
    }
    val startLocalDate = Instant.ofEpochMilli(startDate).atZone(zoneId).toLocalDate()
    val endLocalDate = Instant.ofEpochMilli(endDate).atZone(zoneId).toLocalDate()
    return startDate > endDate || startLocalDate.isAfter(endLocalDate)
  }

  /**
   * Computes a safe `openAt` UTC midnight timestamp for MaterialDatePicker, clamped within
   * `[minUtc, maxUtc]` so opening a past- or future-bounded calendar never violates constraints.
   */
  fun computePickerOpenAt(
    selectedLocalMillis: Long?,
    minUtc: Long?,
    maxUtc: Long?,
    todayUtc: Long,
    zoneId: ZoneId = ZoneId.systemDefault()
  ): Long {
    var candidate = selectedLocalMillis?.let { localTimestampToUtcMidnight(it, zoneId) } ?: todayUtc
    if (minUtc != null && candidate < minUtc) {
      candidate = minUtc
    }
    if (maxUtc != null && candidate > maxUtc) {
      candidate = maxUtc
    }
    return candidate
  }

  /**
   * Formats a local epoch millisecond timestamp for display in the inline Date chip:
   * `"MMM d"` when in [nowYear], or `"MMM d, yyyy"` for other calendar years.
   */
  fun formatShortDateForChip(
    localMillis: Long,
    nowYear: Int? = null,
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
    patternProvider: (Locale, String) -> String = { _, skeleton -> skeleton }
  ): String {
    val localDate = Instant.ofEpochMilli(localMillis).atZone(zoneId).toLocalDate()
    val resolvedNowYear = nowYear ?: LocalDate.now(zoneId).year
    val skeleton = if (localDate.year == resolvedNowYear) "MMM d" else "MMM d, yyyy"
    val pattern = patternProvider(locale, skeleton)
    return try {
      DateTimeFormatter.ofPattern(pattern, locale).format(localDate)
    } catch (_: IllegalArgumentException) {
      DateTimeFormatter.ofPattern(skeleton, locale).format(localDate)
    }
  }

  /**
   * Formats the active Date chip label, returning `null` when neither [startDate] nor [endDate]
   * is set.
   */
  fun formatDateChipLabel(
    startDate: Long?,
    endDate: Long?,
    formatRange: (from: String, through: String) -> String,
    formatFrom: (from: String) -> String,
    formatThrough: (through: String) -> String,
    nowYear: Int? = null,
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
    patternProvider: (Locale, String) -> String = { _, skeleton -> skeleton }
  ): String? {
    val formattedStart = startDate?.let {
      formatShortDateForChip(
        localMillis = it,
        nowYear = nowYear,
        zoneId = zoneId,
        locale = locale,
        patternProvider = patternProvider
      )
    }
    val formattedEnd = endDate?.let {
      formatShortDateForChip(
        localMillis = it,
        nowYear = nowYear,
        zoneId = zoneId,
        locale = locale,
        patternProvider = patternProvider
      )
    }
    return when {
      formattedStart != null && formattedEnd != null -> formatRange(formattedStart, formattedEnd)
      formattedStart != null -> formatFrom(formattedStart)
      formattedEnd != null -> formatThrough(formattedEnd)
      else -> null
    }
  }
}
