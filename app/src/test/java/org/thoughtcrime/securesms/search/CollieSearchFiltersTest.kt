/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

class CollieSearchFiltersTest {

  @Test
  fun utcMidnightRoundTripsAcrossPositiveNegativeAndZeroOffsets() {
    val zones = listOf(
      ZoneId.of("Asia/Tokyo"),       // UTC+9
      ZoneId.of("America/New_York"), // UTC-5 / UTC-4
      ZoneId.of("UTC")               // UTC+0
    )
    val date = LocalDate.of(2026, 6, 15)
    val expectedUtcMidnight = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    for (zone in zones) {
      val localStart = CollieSearchFilterDates.utcMidnightToLocalStartMillis(expectedUtcMidnight, zone)
      val localEnd = CollieSearchFilterDates.utcMidnightToLocalEndMillis(expectedUtcMidnight, zone)

      assertEquals(
        "Start of day should convert back to same UTC midnight for $zone",
        expectedUtcMidnight,
        CollieSearchFilterDates.localTimestampToUtcMidnight(localStart, zone)
      )
      assertEquals(
        "End of day should convert back to same UTC midnight for $zone",
        expectedUtcMidnight,
        CollieSearchFilterDates.localTimestampToUtcMidnight(localEnd, zone)
      )

      val startZdt = Instant.ofEpochMilli(localStart).atZone(zone)
      val endZdt = Instant.ofEpochMilli(localEnd).atZone(zone)
      assertEquals(date, startZdt.toLocalDate())
      assertEquals(LocalTime.MIDNIGHT, startZdt.toLocalTime())
      assertEquals(date, endZdt.toLocalDate())
      assertEquals(LocalTime.of(23, 59, 59, 999_000_000), endZdt.toLocalTime())
    }
  }

  @Test
  fun utcMidnightToLocalEndMillisIsDstSafeOnSpringForwardAndFallBack() {
    val ny = ZoneId.of("America/New_York")

    // Spring forward: 2026-03-08 has 23 hours in America/New_York
    val springForward = LocalDate.of(2026, 3, 8)
    val springUtc = springForward.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val springStart = CollieSearchFilterDates.utcMidnightToLocalStartMillis(springUtc, ny)
    val springEnd = CollieSearchFilterDates.utcMidnightToLocalEndMillis(springUtc, ny)
    assertEquals(23L * 60 * 60 * 1000 - 1L, springEnd - springStart)
    assertEquals(springForward, Instant.ofEpochMilli(springEnd).atZone(ny).toLocalDate())

    // Fall back: 2026-11-01 has 25 hours in America/New_York
    val fallBack = LocalDate.of(2026, 11, 1)
    val fallUtc = fallBack.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val fallStart = CollieSearchFilterDates.utcMidnightToLocalStartMillis(fallUtc, ny)
    val fallEnd = CollieSearchFilterDates.utcMidnightToLocalEndMillis(fallUtc, ny)
    assertEquals(25L * 60 * 60 * 1000 - 1L, fallEnd - fallStart)
    assertEquals(fallBack, Instant.ofEpochMilli(fallEnd).atZone(ny).toLocalDate())
  }

  @Test
  fun computeQuickDateRangeCoversLast7And30DaysInclusivelyAcrossMonthAndYearRollovers() {
    val zone = ZoneId.of("America/New_York")

    // Mid-month
    val midMonth = LocalDate.of(2026, 6, 15)
    val (s7, e7) = CollieSearchFilterDates.computeQuickDateRange(7, today = midMonth, zoneId = zone)
    assertEquals(LocalDate.of(2026, 6, 9), Instant.ofEpochMilli(s7).atZone(zone).toLocalDate())
    assertEquals(midMonth, Instant.ofEpochMilli(e7).atZone(zone).toLocalDate())
    assertTrue(CollieSearchFilterDates.isMatchingQuickDateRange(s7, e7, 7, today = midMonth, zoneId = zone))
    assertFalse(CollieSearchFilterDates.isMatchingQuickDateRange(s7, e7, 30, today = midMonth, zoneId = zone))

    val (s30, e30) = CollieSearchFilterDates.computeQuickDateRange(30, today = midMonth, zoneId = zone)
    assertEquals(LocalDate.of(2026, 5, 17), Instant.ofEpochMilli(s30).atZone(zone).toLocalDate())
    assertEquals(midMonth, Instant.ofEpochMilli(e30).atZone(zone).toLocalDate())
    assertTrue(CollieSearchFilterDates.isMatchingQuickDateRange(s30, e30, 30, today = midMonth, zoneId = zone))

    // Leap-year month rollover (Feb 29, 2024)
    val leapMarch = LocalDate.of(2024, 3, 3)
    val (leapS7, leapE7) = CollieSearchFilterDates.computeQuickDateRange(7, today = leapMarch, zoneId = zone)
    assertEquals(LocalDate.of(2024, 2, 26), Instant.ofEpochMilli(leapS7).atZone(zone).toLocalDate())
    assertEquals(leapMarch, Instant.ofEpochMilli(leapE7).atZone(zone).toLocalDate())

    // Year rollover (Jan 3, 2026)
    val newYear = LocalDate.of(2026, 1, 3)
    val (nyS7, nyE7) = CollieSearchFilterDates.computeQuickDateRange(7, today = newYear, zoneId = zone)
    assertEquals(LocalDate.of(2025, 12, 28), Instant.ofEpochMilli(nyS7).atZone(zone).toLocalDate())
    assertEquals(newYear, Instant.ofEpochMilli(nyE7).atZone(zone).toLocalDate())

    val (nyS30, nyE30) = CollieSearchFilterDates.computeQuickDateRange(30, today = newYear, zoneId = zone)
    assertEquals(LocalDate.of(2025, 12, 5), Instant.ofEpochMilli(nyS30).atZone(zone).toLocalDate())
    assertEquals(newYear, Instant.ofEpochMilli(nyE30).atZone(zone).toLocalDate())
  }

  @Test
  fun isMatchingQuickDateRangeRejectsNullsShiftedOrInvertedBounds() {
    val zone = ZoneOffset.UTC
    val today = LocalDate.of(2026, 6, 15)
    val (start, end) = CollieSearchFilterDates.computeQuickDateRange(7, today = today, zoneId = zone)

    assertFalse(CollieSearchFilterDates.isMatchingQuickDateRange(null, end, 7, today = today, zoneId = zone))
    assertFalse(CollieSearchFilterDates.isMatchingQuickDateRange(start, null, 7, today = today, zoneId = zone))
    assertFalse(CollieSearchFilterDates.isMatchingQuickDateRange(end, start, 7, today = today, zoneId = zone))

    val shiftedStart = LocalDate.of(2026, 6, 8).atStartOfDay(zone).toInstant().toEpochMilli()
    assertFalse(CollieSearchFilterDates.isMatchingQuickDateRange(shiftedStart, end, 7, today = today, zoneId = zone))
  }

  @Test
  fun isDateRangeInvalidHandlesEqualInvertedAndNullCases() {
    val zone = ZoneId.of("Asia/Tokyo")
    val june10Start = LocalDate.of(2026, 6, 10).atStartOfDay(zone).toInstant().toEpochMilli()
    val june10Noon = LocalDateTime.of(2026, 6, 10, 12, 0).atZone(zone).toInstant().toEpochMilli()
    val june10End = LocalDate.of(2026, 6, 11).atStartOfDay(zone).toInstant().toEpochMilli() - 1L
    val june11Start = LocalDate.of(2026, 6, 11).atStartOfDay(zone).toInstant().toEpochMilli()

    assertFalse(CollieSearchFilterDates.isDateRangeInvalid(null, null, zone))
    assertFalse(CollieSearchFilterDates.isDateRangeInvalid(june10Start, null, zone))
    assertFalse(CollieSearchFilterDates.isDateRangeInvalid(null, june10End, zone))
    assertFalse(CollieSearchFilterDates.isDateRangeInvalid(june10Start, june10End, zone))
    assertFalse(CollieSearchFilterDates.isDateRangeInvalid(june10Noon, june10Noon, zone))
    assertFalse(CollieSearchFilterDates.isDateRangeInvalid(june10Start, june11Start, zone))

    // Same day but inverted raw timestamps
    assertTrue(CollieSearchFilterDates.isDateRangeInvalid(june10End, june10Start, zone))
    // Inverted calendar days
    assertTrue(CollieSearchFilterDates.isDateRangeInvalid(june11Start, june10End, zone))
  }

  @Test
  fun computePickerOpenAtClampsWhenBoundsAreInPastOrFuture() {
    val zone = ZoneId.of("America/New_York")
    val todayUtc = LocalDate.of(2026, 6, 15).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val pastMaxUtc = LocalDate.of(2025, 11, 20).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val futureMinUtc = LocalDate.of(2027, 2, 10).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    // Unselected start picker with endDate in the past -> clamps today down to maxUtc
    assertEquals(
      pastMaxUtc,
      CollieSearchFilterDates.computePickerOpenAt(
        selectedLocalMillis = null,
        minUtc = null,
        maxUtc = pastMaxUtc,
        todayUtc = todayUtc,
        zoneId = zone
      )
    )

    // Unselected end picker with startDate in the future -> clamps today up to minUtc
    assertEquals(
      futureMinUtc,
      CollieSearchFilterDates.computePickerOpenAt(
        selectedLocalMillis = null,
        minUtc = futureMinUtc,
        maxUtc = null,
        todayUtc = todayUtc,
        zoneId = zone
      )
    )

    // Selected date within bounds -> opens on selected date
    val inBoundsLocal = LocalDate.of(2025, 11, 5).atStartOfDay(zone).toInstant().toEpochMilli()
    val inBoundsUtc = LocalDate.of(2025, 11, 5).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    assertEquals(
      inBoundsUtc,
      CollieSearchFilterDates.computePickerOpenAt(
        selectedLocalMillis = inBoundsLocal,
        minUtc = null,
        maxUtc = pastMaxUtc,
        todayUtc = todayUtc,
        zoneId = zone
      )
    )

    // Pre-existing invalid selection beyond maxUtc -> clamps safely to maxUtc
    val beyondMaxLocal = LocalDate.of(2026, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
    assertEquals(
      pastMaxUtc,
      CollieSearchFilterDates.computePickerOpenAt(
        selectedLocalMillis = beyondMaxLocal,
        minUtc = null,
        maxUtc = pastMaxUtc,
        todayUtc = todayUtc,
        zoneId = zone
      )
    )

    // Unbounded -> opens at todayUtc
    assertEquals(
      todayUtc,
      CollieSearchFilterDates.computePickerOpenAt(
        selectedLocalMillis = null,
        minUtc = null,
        maxUtc = null,
        todayUtc = todayUtc,
        zoneId = zone
      )
    )
  }

  @Test
  fun formatShortDateAndChipLabelHandleSameYearCrossYearAndSingleBound() {
    val zone = ZoneOffset.UTC
    val may4 = LocalDate.of(2026, 5, 4).atStartOfDay(zone).toInstant().toEpochMilli()
    val may10 = LocalDate.of(2026, 5, 10).atStartOfDay(zone).toInstant().toEpochMilli()
    val dec28PrevYear = LocalDate.of(2025, 12, 28).atStartOfDay(zone).toInstant().toEpochMilli()
    val jan3 = LocalDate.of(2026, 1, 3).atStartOfDay(zone).toInstant().toEpochMilli()

    assertEquals(
      "May 4",
      CollieSearchFilterDates.formatShortDateForChip(may4, nowYear = 2026, zoneId = zone, locale = Locale.US)
    )
    assertEquals(
      "Dec 28, 2025",
      CollieSearchFilterDates.formatShortDateForChip(dec28PrevYear, nowYear = 2026, zoneId = zone, locale = Locale.US)
    )
    assertEquals(
      "4 May",
      CollieSearchFilterDates.formatShortDateForChip(
        localMillis = may4,
        nowYear = 2026,
        zoneId = zone,
        locale = Locale.UK,
        patternProvider = { _, skeleton -> if (skeleton == "MMM d") "d MMM" else "d MMM yyyy" }
      )
    )

    val formatRange: (String, String) -> String = { from, through -> "$from – $through" }
    val formatFrom: (String) -> String = { from -> "From $from" }
    val formatThrough: (String) -> String = { through -> "Through $through" }

    assertNull(
      CollieSearchFilterDates.formatDateChipLabel(
        startDate = null,
        endDate = null,
        formatRange = formatRange,
        formatFrom = formatFrom,
        formatThrough = formatThrough,
        nowYear = 2026,
        zoneId = zone,
        locale = Locale.US
      )
    )
    assertEquals(
      "From May 4",
      CollieSearchFilterDates.formatDateChipLabel(
        startDate = may4,
        endDate = null,
        formatRange = formatRange,
        formatFrom = formatFrom,
        formatThrough = formatThrough,
        nowYear = 2026,
        zoneId = zone,
        locale = Locale.US
      )
    )
    assertEquals(
      "Through May 10",
      CollieSearchFilterDates.formatDateChipLabel(
        startDate = null,
        endDate = may10,
        formatRange = formatRange,
        formatFrom = formatFrom,
        formatThrough = formatThrough,
        nowYear = 2026,
        zoneId = zone,
        locale = Locale.US
      )
    )
    assertEquals(
      "May 4 – May 10",
      CollieSearchFilterDates.formatDateChipLabel(
        startDate = may4,
        endDate = may10,
        formatRange = formatRange,
        formatFrom = formatFrom,
        formatThrough = formatThrough,
        nowYear = 2026,
        zoneId = zone,
        locale = Locale.US
      )
    )
    assertEquals(
      "Dec 28, 2025 – Jan 3",
      CollieSearchFilterDates.formatDateChipLabel(
        startDate = dec28PrevYear,
        endDate = jan3,
        formatRange = formatRange,
        formatFrom = formatFrom,
        formatThrough = formatThrough,
        nowYear = 2026,
        zoneId = zone,
        locale = Locale.US
      )
    )
  }
}
