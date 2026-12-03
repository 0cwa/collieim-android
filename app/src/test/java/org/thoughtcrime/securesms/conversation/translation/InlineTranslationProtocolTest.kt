/*
 * Copyright 2026 0cwa
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.translation

import org.collie.translation.ipc.v1.CapabilitySnapshot
import org.collie.translation.ipc.v1.RouteCapability
import org.collie.translation.ipc.v1.SubmitAck
import org.collie.translation.ipc.v1.TranslationContract
import org.collie.translation.ipc.v1.TranslationRequest
import org.collie.translation.ipc.v1.TranslationResult
import org.collie.translation.ipc.v2.CapabilitySnapshotV2
import org.collie.translation.ipc.v2.ITranslationProviderV2
import org.collie.translation.ipc.v2.TranslationRequestV2
import org.collie.translation.ipc.v2.TranslationRouteMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
  fun pivotRequiresTwoReadyLegsInOneV2Snapshot() {
    val snapshot = pivotSnapshot(listOf(route("es", "en"), route("en", "de"), route("en", "es"), route("en", "zh-Hant")))
    val pivot = TranslationDirection("es", "de", TranslationMode.VIA_ENGLISH)
    val ready = requireNotNull(InlineTranslationCapabilities.parse(snapshot))
    assertTrue(ready.supports(pivot))
    assertFalse(ready.supports(pivot.copy(mode = TranslationMode.DIRECT)))
    assertFalse(ready.supports(pivot.copy(target = "es")))
    assertFalse(ready.supports(pivot.copy(target = "en")))
    assertEquals(listOf("es"), ready.pivotSources())
    assertEquals(listOf("de", "zh-Hant"), ready.pivotTargets("es"))
    assertTrue(ready.pivotTargets("en").isEmpty())

    for (routes in listOf(
      listOf(route("en", "de")),
      listOf(route("es", "en")),
      listOf(route("es", "en"), route("en", "de", TranslationContract.READINESS_NEEDS_SETUP))
    )) {
      val removed = requireNotNull(InlineTranslationCapabilities.parse(pivotSnapshot(routes)))
      assertFalse(removed.supports(pivot))
      assertTrue(removed.pivotSources().isEmpty())
    }

    val directAlternative = requireNotNull(InlineTranslationCapabilities.parse(pivotSnapshot(listOf(route("es", "en"), route("es", "de")))))
    assertTrue(directAlternative.supports(pivot.copy(mode = TranslationMode.DIRECT)))
    assertFalse(directAlternative.supports(pivot))
  }

  @Test
  fun pivotConnectionSendsOneExplicitV2RequestForTheOuterPair() {
    val calls = mutableListOf<TranslationRequestV2>()
    val remote = object : ITranslationProviderV2.Default() {
      override fun submitTranslation(request: TranslationRequestV2): SubmitAck {
        calls += request
        return SubmitAck()
      }
    }
    val request = TranslationRequest().apply {
      sourceTag = "es"
      targetTag = "de"
      text = "Buenos días."
    }
    PivotConnection(remote).submitTranslation(request)
    val sent = calls.single()
    assertSame(request, sent.request)
    assertEquals(TranslationRouteMode.VIA_ENGLISH, sent.routeMode)
  }

  @Test
  fun onlyTheExplicitV2EnglishCapabilityEnablesPivot() {
    val routes = listOf(route("es", "en"), route("en", "de"))
    val pivot = TranslationDirection("es", "de", TranslationMode.VIA_ENGLISH)
    val v1 = requireNotNull(InlineTranslationCapabilities.parse(snapshot().apply { this.routes = routes }))
    assertFalse(v1.supports(pivot))

    for (tag in listOf(null, "en-US", "EN", "es")) {
      val alternative = requireNotNull(InlineTranslationCapabilities.parse(pivotSnapshot(routes).apply { pivotTag = tag }))
      assertFalse(alternative.supports(pivot))
      assertEquals(v1.readyDirections, alternative.readyDirections)
    }
    assertNull(InlineTranslationCapabilities.parse(CapabilitySnapshotV2()))
    assertNull(InlineTranslationCapabilities.parse(pivotSnapshot(routes).apply {
      requireNotNull(capabilities).minSupportedClientVersion = 1
    }))
    assertNull(InlineTranslationCapabilities.parse(pivotSnapshot(routes).apply {
      requireNotNull(capabilities).protocolVersion = 3
    }))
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

  private fun pivotSnapshot(routes: List<RouteCapability>) = CapabilitySnapshotV2().apply {
    pivotTag = "en"
    capabilities = snapshot().apply {
      protocolVersion = 2
      minSupportedClientVersion = 2
      this.routes = routes
    }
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
