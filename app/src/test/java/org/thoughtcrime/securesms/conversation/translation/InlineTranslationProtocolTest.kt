/*
 * Copyright 2026 0cwa
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.translation

import org.collie.translation.ipc.v1.CapabilitySnapshot
import org.collie.translation.ipc.v1.RouteCapability
import org.collie.translation.ipc.v1.TranslationContract
import org.collie.translation.ipc.v1.TranslationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InlineTranslationProtocolTest {
  @Test
  fun onlyAdvertisedReadyDirectionsAreUsable() {
    val snapshot = snapshot().apply {
      routes = listOf(
        route("es", "en"),
        route("en", "de"),
        route("de", "en"),
        route("en", "zh-Hant"),
        route("en", "es", TranslationContract.READINESS_NEEDS_SETUP)
      )
    }
    val ready = requireNotNull(InlineTranslationCapabilities.parse(snapshot))
    assertEquals(
      setOf(TranslationDirection("es", "en"), TranslationDirection("en", "de"), TranslationDirection("de", "en"), TranslationDirection("en", "zh-Hant")),
      ready.readyDirections
    )

    snapshot.routes = listOf(route("en", "de"), route("en", "zh-Hant"))
    snapshot.capabilityEpoch++
    val afterRemoval = requireNotNull(InlineTranslationCapabilities.parse(snapshot))
    assertEquals(setOf(TranslationDirection("en", "de"), TranslationDirection("en", "zh-Hant")), afterRemoval.readyDirections)
    assertFalse(afterRemoval.matches(ready.capabilityEpoch, ready.grantEpoch))

    snapshot.routes = emptyList()
    snapshot.capabilityEpoch++
    assertTrue(requireNotNull(InlineTranslationCapabilities.parse(snapshot)).readyDirections.isEmpty())
  }

  @Test
  fun negotiatesV1WithAnAdditiveProviderButRejectsDisjointVersions() {
    assertNotNull(InlineTranslationCapabilities.parse(snapshot().apply { protocolVersion = 2 }))
    assertNull(InlineTranslationCapabilities.parse(snapshot().apply { protocolVersion = 2; minSupportedClientVersion = 2 }))
  }

  @Test
  fun grantAndLimitsMustBeValidBeforeAnyDirectionIsUsable() {
    assertNull(InlineTranslationCapabilities.parse(snapshot().apply { statusCode = TranslationContract.STATUS_GRANT_REQUIRED }))
    assertNull(InlineTranslationCapabilities.parse(snapshot().apply { grantEpoch = 0 }))
    assertNull(InlineTranslationCapabilities.parse(snapshot().apply { maxInputUtf16 = TranslationContract.MAX_INPUT_UTF16 + 1 }))
    assertNull(InlineTranslationCapabilities.parse(snapshot().apply { providerFlags = 0x80 }))
    assertNull(InlineTranslationCapabilities.parse(snapshot().apply { routes = null }))
  }

  @Test
  fun malformedDuplicateAndOversizedCatalogsFailClosed() {
    assertNull(InlineTranslationCapabilities.parse(snapshot().apply { routes = listOf(route("iw", "en")) }))
    assertNull(InlineTranslationCapabilities.parse(snapshot().apply { routes = listOf(route("en-us", "en")) }))
    assertNull(InlineTranslationCapabilities.parse(snapshot().apply { routes = listOf(route("es", "es")) }))
    assertNull(InlineTranslationCapabilities.parse(snapshot().apply { routes = listOf(route("es", "en"), route("es", "en")) }))
    assertNull(InlineTranslationCapabilities.parse(snapshot().apply {
      routes = List(TranslationContract.MAX_ROUTES + 1) { route("es", "en") }
    }))
  }

  @Test
  fun checksBothNegotiatedUnicodeLimitsWithoutReplacingInvalidSurrogates() {
    val caps = requireNotNull(InlineTranslationCapabilities.parse(snapshot().apply {
      maxInputUtf16 = 3
      maxInputUtf8 = 4
    }))
    assertTrue(caps.acceptsInput("🦺"))
    assertFalse(caps.acceptsInput("🦺a"))
    assertFalse(caps.acceptsInput("abcd"))
    assertFalse(caps.acceptsInput("\uD800a"))
    assertFalse(caps.acceptsInput("\uDC00"))
  }

  @Test
  fun staleUnrelatedAndFailedRepliesCannotProduceText() {
    val caps = requireNotNull(InlineTranslationCapabilities.parse(snapshot()))
    val result = TranslationResult().apply {
      sessionToken = SESSION
      requestToken = REQUEST
      statusCode = TranslationContract.STATUS_OK
      translatedText = "<b>an actual string</b>"
      capabilityEpoch = 7
      grantEpoch = 2
    }

    assertTrue(caps.isReplyTo(result, SESSION, REQUEST))
    assertEquals("<b>an actual string</b>", caps.output(result))
    assertFalse(caps.isReplyTo(result, "next_session", REQUEST))
    assertFalse(caps.isReplyTo(result, SESSION, "old_request"))
    result.capabilityEpoch = 6
    assertFalse(caps.isReplyTo(result, SESSION, REQUEST))
    result.capabilityEpoch = 7
    result.grantEpoch = 1
    assertFalse(caps.isReplyTo(result, SESSION, REQUEST))
    result.statusCode = TranslationContract.STATUS_CANCELLED
    assertNull(caps.output(result))
  }

  private fun snapshot() = CapabilitySnapshot().apply {
    statusCode = TranslationContract.STATUS_OK
    protocolVersion = 1
    minSupportedClientVersion = 1
    capabilityEpoch = 7
    grantEpoch = 2
    maxInputUtf16 = TranslationContract.MAX_INPUT_UTF16
    maxInputUtf8 = TranslationContract.MAX_INPUT_UTF8
    maxOutputUtf16 = TranslationContract.MAX_OUTPUT_UTF16
    maxOutputUtf8 = TranslationContract.MAX_OUTPUT_UTF8
    maxOutstandingPerCaller = 1
    routes = listOf(route("es", "en"))
  }

  private fun route(source: String, target: String, ready: Int = TranslationContract.READINESS_READY) = RouteCapability().apply {
    sourceTag = source
    targetTag = target
    readiness = ready
    supportedDetectionModes = TranslationContract.DETECTION_FIXED_SOURCE
  }

  companion object {
    private const val SESSION = "session_0123456789"
    private const val REQUEST = "opaque-request"
  }
}
