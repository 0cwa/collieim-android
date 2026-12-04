/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.collie.criteria

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Test
import java.security.MessageDigest

/** Runs the cross-platform fixtures shared with Collie Desktop. */
class CriteriaParityFixturesTest {

  private val fixtureBytes = resource("collie/criteria-parity-fixtures.json")
  private val fixtures = Json.parseToJsonElement(fixtureBytes.decodeToString()).jsonObject
  private val oracle = Json.parseToJsonElement(resource("collie/criteria-parity-reasons-v1.json").decodeToString()).jsonObject

  private val chats = fixtures.getValue("chatDataset").jsonArray.map { chatItem(it.jsonObject) }
  private val stories = fixtures.getValue("storyDataset").jsonArray.map { storyItem(it.jsonObject) }

  @Test
  fun `the reasons oracle is pinned to these fixtures`() {
    val sha = MessageDigest.getInstance("SHA-256").digest(fixtureBytes).joinToString("") { "%02x".format(it) }
    assertThat(sha).isEqualTo(oracle.getValue("fixtureSha256").jsonPrimitive.content)
  }

  @Test
  fun `every case matches the expected ids in order`() {
    val cases = fixtures.getValue("cases").jsonArray
    assertThat(cases.size).isEqualTo(6)
    cases.forEach { element ->
      val case = element.jsonObject
      val spec = CollieCriteriaJson.parse(case.getValue("spec"))
      val expected = case.getValue("expectedMatchedIdsInOrder").jsonArray.map { it.jsonPrimitive.content }
      val actual = CollieCriteriaEngine.filterAndSort(spec, itemsFor(spec)).map { it.id }
      assertThat(actual, name = case.getValue("name").jsonPrimitive.content).isEqualTo(expected)
    }
  }

  @Test
  fun `every item explanation matches the shared reasons oracle`() {
    val specs = fixtures.getValue("cases").jsonArray.associate { it.jsonObject.getValue("name").jsonPrimitive.content to CollieCriteriaJson.parse(it.jsonObject.getValue("spec")) }
    var pairs = 0
    oracle.getValue("cases").jsonArray.forEach { element ->
      val case = element.jsonObject
      val name = case.getValue("name").jsonPrimitive.content
      val spec = specs.getValue(name)
      val byId = case.getValue("byId").jsonObject
      val items = itemsFor(spec)
      assertThat(byId.keys, name = name).isEqualTo(items.map { it.id }.toSet())
      items.forEach { item ->
        val actual = CollieCriteriaEngine.evaluate(spec, item).toOracle()
        assertThat(actual, name = "$name/${item.id}").isEqualTo(oracleExplanation(byId.getValue(item.id).jsonObject))
        pairs++
      }
    }
    assertThat(pairs).isEqualTo(26)
  }

  @Test
  fun `full diagnostics do not change the oracle projection`() {
    fixtures.getValue("cases").jsonArray.forEach { element ->
      val spec = CollieCriteriaJson.parse(element.jsonObject.getValue("spec"))
      itemsFor(spec).forEach { item ->
        assertThat(CollieCriteriaEngine.evaluate(spec, item, fullDiagnostics = true).toOracle()).isEqualTo(CollieCriteriaEngine.evaluate(spec, item).toOracle())
      }
    }
  }

  @Test
  fun `every fixture spec survives a JSON round trip`() {
    fixtures.getValue("cases").jsonArray.forEach { element ->
      val spec = CollieCriteriaJson.parse(element.jsonObject.getValue("spec"))
      assertThat(CollieCriteriaJson.parse(CollieCriteriaJson.toJsonString(spec))).isEqualTo(spec)
    }
  }

  @Test
  fun `the shipped reason codes are the oracle decisions`() {
    assertThat(CriteriaReasonCode.entries.map { it.wire }).containsExactly("exclude_id", "include_id", "except", "group", "no_group")
  }

  @Test
  fun `supplemental shared sort cases`() {
    val data = Json.parseToJsonElement(resource("collie/criteria-sort-parity-v1.json").decodeToString()).jsonObject
    val chatItems = data.getValue("chatDataset").jsonArray.map { element ->
      val obj = element.jsonObject
      ChatCriteriaItem(id = obj.getValue("id").jsonPrimitive.content, type = ChatType.DIRECT,
        isUnread = obj["isUnread"]?.jsonPrimitive?.booleanOrNull,
        isPinned = obj.getValue("isPinned").jsonPrimitive.boolean,
        lastActivityMs = obj["lastActivityMs"]?.jsonPrimitive?.long)
    }
    val storyItems = data.getValue("storyDataset").jsonArray.map { element ->
      val obj = element.jsonObject
      StoryCriteriaItem(id = obj.getValue("id").jsonPrimitive.content,
        hasLocation = obj.getValue("hasLocation").jsonPrimitive.boolean,
        locationLat = obj["locationLat"]?.jsonPrimitive?.doubleOrNull,
        locationLng = obj["locationLng"]?.jsonPrimitive?.doubleOrNull,
        locationRadiusMeters = obj["locationRadiusMeters"]?.jsonPrimitive?.doubleOrNull,
        createdAtMs = obj["createdAtMs"]?.jsonPrimitive?.long)
    }
    val cases = data.getValue("cases").jsonArray
    assertThat(cases.size).isEqualTo(5)
    cases.forEach { element ->
      val case = element.jsonObject
      val domain = case.getValue("domain").jsonPrimitive.content
      val spec = CollieCriteriaJson.parse(Json.parseToJsonElement("""{"schemaVersion":1,"domain":"$domain","sort":${case.getValue("sort")}}"""))
      val items: List<CriteriaItem> = if (domain == "chat") chatItems else storyItems
      val actual = CriteriaSorter.sort(items, spec.sort, spec.domain).map { it.id }
      val expected = case.getValue("expectedSortedIds").jsonArray.map { it.jsonPrimitive.content }
      assertThat(actual, name = case.getValue("name").jsonPrimitive.content).isEqualTo(expected)
    }
  }

  private fun itemsFor(spec: CollieCriteriaSpec): List<CriteriaItem> = if (spec.domain == CriteriaDomain.CHAT) chats else stories

  private fun oracleExplanation(obj: JsonObject) = OracleExplanation(
    decision = obj.getValue("decision").jsonPrimitive.content,
    exceptIndex = obj["exceptIndex"]?.jsonPrimitive?.int,
    groupId = obj["groupId"]?.jsonPrimitive?.content,
    conditionResults = obj["conditionResults"]?.jsonArray?.map { group -> group.jsonArray.map { it.jsonPrimitive.boolean } }
  )

  companion object {
    fun resource(path: String): ByteArray =
      requireNotNull(CriteriaParityFixturesTest::class.java.classLoader!!.getResourceAsStream(path)) { "Missing test resource $path" }.use { it.readBytes() }

    private fun JsonObject.str(key: String): String? = this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content
    private fun JsonObject.num(key: String): Double? = this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.doubleOrNull
    private fun JsonObject.bool(key: String): Boolean? = this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.booleanOrNull
    private fun JsonElement?.strings(): List<String> = (this as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()

    fun chatItem(obj: JsonObject) = ChatCriteriaItem(
      id = obj.str("id")!!,
      type = obj.str("type")!!,
      title = obj.str("title"),
      groupMemberCount = obj.num("groupMemberCount")?.toInt(),
      isUnread = obj.bool("isUnread") ?: false,
      hasUnreadMention = obj.bool("hasUnreadMention") ?: false,
      isMuted = obj.bool("isMuted") ?: false,
      isPinned = obj.bool("isPinned") ?: false,
      isInContacts = obj.bool("isInContacts") ?: false,
      hasDisappearingTimer = obj.bool("hasDisappearingTimer") ?: false,
      lastActivityMs = obj["lastActivityMs"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.long
    )

    fun storyItem(obj: JsonObject): StoryCriteriaItem {
      val tags = obj.getValue("tags").jsonObject
      return StoryCriteriaItem(
        id = obj.str("id")!!,
        sourceContextType = obj.str("sourceContextType"),
        immediateSender = obj.str("immediateSender"),
        sourceGroup = obj.str("sourceGroup"),
        originType = obj.str("originType"),
        hopCount = obj.num("hopCount")?.toInt(),
        corroboratingFriendCount = obj.num("corroboratingFriendCount")?.toInt(),
        tags = StoryTags(tags["original"].strings(), tags["sender"].strings(), tags["inherited"].strings(), tags["private"].strings()),
        sharingPreference = obj.str("sharingPreference"),
        hasCollieMetadata = obj.bool("hasCollieMetadata"),
        hasLocation = obj.bool("hasLocation") ?: false,
        locationPrecision = obj.str("locationPrecision"),
        locationLat = obj.num("locationLat"),
        locationLng = obj.num("locationLng"),
        locationRadiusMeters = obj.num("locationRadiusMeters"),
        hasDirectionArrow = obj.bool("hasDirectionArrow"),
        format = obj.str("format"),
        text = obj.str("text"),
        remainingHours = obj["remainingHours"]?.jsonPrimitive?.double,
        createdAtMs = obj["createdAtMs"]?.jsonPrimitive?.long,
        expiresAtMs = obj["expiresAtMs"]?.jsonPrimitive?.long
      )
    }
  }
}
