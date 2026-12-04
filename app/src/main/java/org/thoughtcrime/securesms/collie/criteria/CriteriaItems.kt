/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.collie.criteria

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** A snapshot of the facts a rule can test. Callers build these from local data only. */
sealed interface CriteriaItem {
  val id: String
  val domain: CriteriaDomain
}

data class ChatCriteriaItem(
  override val id: String,
  /** One of [ChatType]. */
  val type: String,
  val title: String? = null,
  /** Active full members including self; null for 1:1 chats or when unknown. */
  val groupMemberCount: Int? = null,
  val isUnread: Boolean? = false,
  val hasUnreadMention: Boolean = false,
  val isMuted: Boolean = false,
  val isPinned: Boolean = false,
  val isInContacts: Boolean = false,
  val hasDisappearingTimer: Boolean = false,
  val lastActivityMs: Long? = null
) : CriteriaItem {
  override val domain: CriteriaDomain get() = CriteriaDomain.CHAT
}

data class StoryTags(
  val original: List<String> = emptyList(),
  val sender: List<String> = emptyList(),
  val inherited: List<String> = emptyList(),
  val private: List<String> = emptyList()
) {
  fun inScope(scope: TagScope): List<String> = when (scope) {
    TagScope.ORIGINAL_ONLY -> original
    TagScope.ORIGINAL_AND_SENDER -> original + sender
    TagScope.ALL_SHARED -> original + sender + inherited
    TagScope.PRIVATE_ONLY -> private
  }
}

data class StoryCriteriaItem(
  override val id: String,
  val sourceContextType: String? = null,
  val immediateSender: String? = null,
  val sourceGroup: String? = null,
  /** Ids of my distribution lists that contain the immediate sender. */
  val senderDistributionListIds: List<String>? = null,
  val originType: String? = null,
  val hopCount: Int? = null,
  val corroboratingFriendCount: Int? = null,
  val tags: StoryTags = StoryTags(),
  val sharingPreference: String? = null,
  val hasCollieMetadata: Boolean? = null,
  val hasLocation: Boolean = false,
  val locationPrecision: String? = null,
  val locationLat: Double? = null,
  val locationLng: Double? = null,
  val locationRadiusMeters: Double? = null,
  val hasDirectionArrow: Boolean? = null,
  val format: String? = null,
  val text: String? = null,
  val remainingHours: Double? = null,
  val createdAtMs: Long? = null,
  val expiresAtMs: Long? = null
) : CriteriaItem {
  override val domain: CriteriaDomain get() = CriteriaDomain.STORY

  /** The story position, or null when it has none. Absent locations never match an area. */
  val location: GeoPoint?
    get() = if (hasLocation && locationLat != null && locationLng != null && locationLat in -90.0..90.0 && locationLng in -180.0..180.0) GeoPoint(locationLat, locationLng) else null
}

/** Pure local WGS-84 helpers. No network or platform geocoder is involved. */
object GeoMath {
  const val EARTH_RADIUS_METERS = 6_371_000.0

  fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
    val lat1 = Math.toRadians(a.lat)
    val lat2 = Math.toRadians(b.lat)
    val dLat = lat2 - lat1
    val dLng = Math.toRadians(b.lng - a.lng)
    val h = sin(dLat / 2).let { it * it } + cos(lat1) * cos(lat2) * sin(dLng / 2).let { it * it }
    return 2 * EARTH_RADIUS_METERS * asin(min(1.0, sqrt(h)))
  }

  /** True when a story circle at [point] with [storyRadiusMeters] lies within [area] by its mode. */
  fun isWithin(area: CriteriaValue.Area, point: GeoPoint, storyRadiusMeters: Double): Boolean {
    val distance = distanceMeters(GeoPoint(area.lat, area.lng), point)
    val radius = storyRadiusMeters.coerceAtLeast(0.0)
    return when (area.approximateMode) {
      ApproximateMode.INTERSECTS -> distance <= area.radiusMeters + radius
      ApproximateMode.FULLY_INSIDE -> distance + radius <= area.radiusMeters
    }
  }
}
