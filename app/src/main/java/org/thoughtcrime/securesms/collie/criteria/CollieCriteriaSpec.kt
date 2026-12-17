/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.collie.criteria

/**
 * A device-local rule shared by Chat Tabs and story rules (schema version 1).
 *
 * An item matches when, in this order:
 * 1. its id is in [alwaysExcludeIds]: never;
 * 2. its id is in [alwaysIncludeIds]: always;
 * 3. any condition in [except] matches: never;
 * 4. otherwise when every condition of at least one group in [matchGroups] matches.
 *
 * Field and operator names are kept as their wire strings so a rule written by a newer
 * client still round-trips; conditions this client does not understand never match.
 */
data class CollieCriteriaSpec(
  val domain: CriteriaDomain,
  val matchGroups: List<MatchGroup> = emptyList(),
  val except: List<CriteriaCondition> = emptyList(),
  val alwaysIncludeIds: List<String> = emptyList(),
  val alwaysExcludeIds: List<String> = emptyList(),
  val sort: SortSpec = SortSpec.defaultFor(domain),
  val schemaVersion: Int = SCHEMA_VERSION
) {
  companion object {
    const val SCHEMA_VERSION = 1

    fun empty(domain: CriteriaDomain): CollieCriteriaSpec = CollieCriteriaSpec(domain = domain)
  }
}

/** All [conditions] must match. An empty list matches everything (vacuous AND). */
data class MatchGroup(
  val id: String,
  val conditions: List<CriteriaCondition> = emptyList()
)

data class CriteriaCondition(
  val field: String,
  val op: String,
  val value: CriteriaValue = CriteriaValue.None,
  val scope: TagScope? = null
) {
  constructor(field: CriteriaField, op: CriteriaOperator, value: CriteriaValue = CriteriaValue.None, scope: TagScope? = null) :
    this(field.wire, op.wire, value, scope)

  val knownField: CriteriaField? get() = CriteriaField.fromWire(this.field)
  val knownOperator: CriteriaOperator? get() = CriteriaOperator.fromWire(op)
}

sealed interface CriteriaValue {
  data object None : CriteriaValue
  data class Text(val value: String) : CriteriaValue
  data class TextList(val values: List<String>) : CriteriaValue
  data class Number(val value: Double) : CriteriaValue
  data class Bool(val value: Boolean) : CriteriaValue

  /** Inclusive bounds; a null bound is open. */
  data class Range(val min: Double?, val max: Double?) : CriteriaValue

  /** A saved WGS-84 pin with a radius, evaluated on the device only. */
  data class Area(
    val lat: Double,
    val lng: Double,
    val radiusMeters: Double,
    val approximateMode: ApproximateMode = ApproximateMode.INTERSECTS
  ) : CriteriaValue

  /** A value shape this client does not understand, kept verbatim as JSON text. */
  data class Unknown(val json: String) : CriteriaValue
}

enum class CriteriaDomain(val wire: String) {
  CHAT("chat"),
  STORY("story");

  companion object {
    fun fromWire(wire: String): CriteriaDomain? = entries.firstOrNull { it.wire == wire }
  }
}

/** How a story's approximate location circle is compared with an area. */
enum class ApproximateMode(val wire: String) {
  /** The circles overlap: `distance <= areaRadius + storyRadius`. */
  INTERSECTS("intersects"),

  /** The story circle lies inside the area: `distance + storyRadius <= areaRadius`. */
  FULLY_INSIDE("fully_inside");

  companion object {
    fun fromWire(wire: String?): ApproximateMode? = entries.firstOrNull { it.wire == wire }
  }
}

/** Which story tags a `story.tags` condition trusts. */
enum class TagScope(val wire: String) {
  /** Tags set by the original author. The default: later hops cannot inject tags. */
  ORIGINAL_ONLY("original_only"),

  /** Original tags plus tags added by the friend who sent it to me. */
  ORIGINAL_AND_SENDER("original_and_sender"),

  /** Original, immediate-sender and earlier-hop tags. */
  ALL_SHARED("all_shared"),

  /** Only my own private tags, which never leave my devices. */
  PRIVATE_ONLY("private_only");

  companion object {
    val DEFAULT = ORIGINAL_ONLY
    fun fromWire(wire: String?): TagScope? = entries.firstOrNull { it.wire == wire }
  }
}

enum class ValueKind {
  SET,
  ENUM,
  NUMBER,
  BOOLEAN,
  GEO,
  TEXT;

  val operators: List<CriteriaOperator>
    get() = CriteriaOperator.entries.filter { it.kind == this }
}

enum class CriteriaOperator(val wire: String, val kind: ValueKind) {
  HAS_ANY("has_any", ValueKind.SET),
  HAS_ALL("has_all", ValueKind.SET),
  HAS_NONE("has_none", ValueKind.SET),
  IS_EMPTY("is_empty", ValueKind.SET),
  IS_NOT_EMPTY("is_not_empty", ValueKind.SET),
  IS("is", ValueKind.ENUM),
  IS_NOT("is_not", ValueKind.ENUM),
  IS_ANY_OF("is_any_of", ValueKind.ENUM),
  GTE("gte", ValueKind.NUMBER),
  LTE("lte", ValueKind.NUMBER),
  BETWEEN("between", ValueKind.NUMBER),
  EQ("eq", ValueKind.NUMBER),
  IS_TRUE("is_true", ValueKind.BOOLEAN),
  IS_FALSE("is_false", ValueKind.BOOLEAN),
  WITHIN_AREA("within_area", ValueKind.GEO),
  OUTSIDE_AREA("outside_area", ValueKind.GEO),
  CONTAINS("contains", ValueKind.TEXT),
  NOT_CONTAINS("not_contains", ValueKind.TEXT);

  companion object {
    fun fromWire(wire: String): CriteriaOperator? = entries.firstOrNull { it.wire == wire }
  }
}

/**
 * Every field this client can evaluate. [options] lists the closed set of enum values;
 * an empty list means free values such as ACIs or group ids.
 */
enum class CriteriaField(
  val wire: String,
  val domain: CriteriaDomain,
  val kind: ValueKind,
  val options: List<String> = emptyList()
) {
  CHAT_TYPE("chat.type", CriteriaDomain.CHAT, ValueKind.ENUM, listOf(ChatType.DIRECT, ChatType.GROUP, ChatType.NOTE_TO_SELF)),

  /** Active full members including self. Absent or zero never satisfies a number operator. */
  CHAT_GROUP_MEMBER_COUNT("chat.groupMemberCount", CriteriaDomain.CHAT, ValueKind.NUMBER),
  CHAT_IS_UNREAD("chat.isUnread", CriteriaDomain.CHAT, ValueKind.BOOLEAN),
  CHAT_HAS_UNREAD_MENTION("chat.hasUnreadMention", CriteriaDomain.CHAT, ValueKind.BOOLEAN),
  CHAT_IS_MUTED("chat.isMuted", CriteriaDomain.CHAT, ValueKind.BOOLEAN),
  CHAT_IS_PINNED("chat.isPinned", CriteriaDomain.CHAT, ValueKind.BOOLEAN),
  CHAT_IS_IN_CONTACTS("chat.isInContacts", CriteriaDomain.CHAT, ValueKind.BOOLEAN),
  CHAT_HAS_DISAPPEARING_TIMER("chat.hasDisappearingTimer", CriteriaDomain.CHAT, ValueKind.BOOLEAN),

  /** Folder ids whose own rules match the chat; supports has_any, has_all and has_none. */
  CHAT_IN_FOLDER("chat.inFolder", CriteriaDomain.CHAT, ValueKind.SET),
  CHAT_TITLE("chat.title", CriteriaDomain.CHAT, ValueKind.TEXT),

  STORY_SOURCE_CONTEXT_TYPE("story.sourceContextType", CriteriaDomain.STORY, ValueKind.ENUM, listOf("direct_friend", "group")),
  STORY_IMMEDIATE_SENDER("story.immediateSender", CriteriaDomain.STORY, ValueKind.ENUM),
  STORY_SOURCE_GROUP("story.sourceGroup", CriteriaDomain.STORY, ValueKind.ENUM),
  STORY_SENDER_IN_DISTRIBUTION_LIST("story.senderInDistributionList", CriteriaDomain.STORY, ValueKind.SET),
  STORY_ORIGIN_TYPE("story.originType", CriteriaDomain.STORY, ValueKind.ENUM, listOf("original", "repost")),
  STORY_HOP_COUNT("story.hopCount", CriteriaDomain.STORY, ValueKind.NUMBER),
  STORY_CORROBORATING_FRIEND_COUNT("story.corroboratingFriendCount", CriteriaDomain.STORY, ValueKind.NUMBER),
  STORY_TAGS("story.tags", CriteriaDomain.STORY, ValueKind.SET),
  STORY_SHARING_PREFERENCE("story.sharingPreference", CriteriaDomain.STORY, ValueKind.ENUM, listOf("allow", "unspecified", "request_not_to")),
  STORY_HAS_COLLIE_METADATA("story.hasCollieMetadata", CriteriaDomain.STORY, ValueKind.BOOLEAN),
  STORY_HAS_LOCATION("story.hasLocation", CriteriaDomain.STORY, ValueKind.BOOLEAN),
  STORY_LOCATION_PRECISION("story.locationPrecision", CriteriaDomain.STORY, ValueKind.ENUM, listOf("exact", "approximate")),
  STORY_HAS_DIRECTION_ARROW("story.hasDirectionArrow", CriteriaDomain.STORY, ValueKind.BOOLEAN),
  STORY_GEO_AREA("story.geoArea", CriteriaDomain.STORY, ValueKind.GEO),
  STORY_FORMAT("story.format", CriteriaDomain.STORY, ValueKind.ENUM, listOf("photo", "video", "text")),
  STORY_TEXT("story.text", CriteriaDomain.STORY, ValueKind.TEXT),
  STORY_REMAINING_HOURS("story.remainingHours", CriteriaDomain.STORY, ValueKind.NUMBER);

  val operators: List<CriteriaOperator>
    get() = if (this == CHAT_IN_FOLDER) {
      listOf(CriteriaOperator.HAS_ANY, CriteriaOperator.HAS_ALL, CriteriaOperator.HAS_NONE)
    } else {
      kind.operators
    }

  companion object {
    fun fromWire(wire: String): CriteriaField? = entries.firstOrNull { it.wire == wire }
    fun forDomain(domain: CriteriaDomain): List<CriteriaField> = entries.filter { it.domain == domain }
  }
}

object ChatType {
  const val DIRECT = "direct"
  const val GROUP = "group"
  const val NOTE_TO_SELF = "note_to_self"
}

enum class SortDirection(val wire: String) {
  ASC("asc"),
  DESC("desc");

  companion object {
    fun fromWire(wire: String?): SortDirection? = entries.firstOrNull { it.wire == wire }
  }
}

/** Sort keys. [direction] applies to the key value, e.g. `soonestExpiring` + `asc` = earliest expiry first. */
enum class SortKey(val wire: String, val domain: CriteriaDomain?, val naturalDirection: SortDirection) {
  DEFAULT("default", null, SortDirection.DESC),
  LAST_ACTIVITY("lastActivity", CriteriaDomain.CHAT, SortDirection.DESC),
  UNREAD_FIRST("unreadFirst", CriteriaDomain.CHAT, SortDirection.DESC),
  ALPHABETICAL("alphabetical", CriteriaDomain.CHAT, SortDirection.ASC),
  GROUP_SIZE("groupSize", CriteriaDomain.CHAT, SortDirection.DESC),
  NEWEST("newest", CriteriaDomain.STORY, SortDirection.DESC),
  SOONEST_EXPIRING("soonestExpiring", CriteriaDomain.STORY, SortDirection.ASC),
  MOST_FRIENDS_SHARED("mostFriendsShared", CriteriaDomain.STORY, SortDirection.DESC),
  NEAREST_TO_AREA("nearestToArea", CriteriaDomain.STORY, SortDirection.ASC);

  companion object {
    fun fromWire(wire: String): SortKey? = entries.firstOrNull { it.wire == wire }
    fun forDomain(domain: CriteriaDomain): List<SortKey> = entries.filter { it.domain == domain }
  }
}

/**
 * [primary] stays a wire string so unknown keys round-trip; they sort by the tie-breakers only.
 * [anchor] is the pin `nearestToArea` measures from.
 */
data class SortSpec(
  val primary: String = SortKey.DEFAULT.wire,
  val direction: SortDirection = SortDirection.DESC,
  val pinnedFirst: Boolean = false,
  val anchor: GeoPoint? = null
) {
  val knownKey: SortKey? get() = SortKey.fromWire(primary)

  companion object {
    fun defaultFor(domain: CriteriaDomain): SortSpec = when (domain) {
      CriteriaDomain.CHAT -> SortSpec(SortKey.LAST_ACTIVITY.wire, SortDirection.DESC, pinnedFirst = true)
      CriteriaDomain.STORY -> SortSpec(SortKey.NEWEST.wire, SortDirection.DESC, pinnedFirst = false)
    }
  }
}

data class GeoPoint(val lat: Double, val lng: Double)
