/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messages.durable

import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.signal.core.util.UuidUtil
import org.whispersystems.signalservice.internal.push.Envelope
import java.util.UUID

class IncomingDeliveryIdTest {

  @Test
  fun serverGuidBinaryAndStringNormalizeToSameGuidId() {
    val uuid = UUID.fromString("12345678-1234-4123-8123-123456789abc")
    val fromString = Envelope(serverGuid = uuid.toString().uppercase(), clientTimestamp = 100L)
    val fromBinary = Envelope(serverGuidBinary = UuidUtil.toByteArray(uuid).toByteString(), clientTimestamp = 200L)

    assertEquals("guid:$uuid", IncomingDeliveryId.of(fromString))
    assertEquals(IncomingDeliveryId.of(fromString), IncomingDeliveryId.of(fromBinary))
  }

  @Test
  fun fallbackHashIgnoresTransportMetadataAndUnknownUuid() {
    val content = byteArrayOf(1, 2, 3, 4, 5).toByteString()
    val first = Envelope(
      type = Envelope.Type.DOUBLE_RATCHET,
      sourceServiceId = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
      sourceDeviceId = 1,
      clientTimestamp = 1_700_000_000L,
      content = content,
      serverGuid = UuidUtil.UNKNOWN_UUID.toString(),
      serverTimestamp = 1_700_000_001L,
      urgent = true,
    )
    val redelivered = first.copy(
      serverGuid = null,
      serverGuidBinary = null,
      serverTimestamp = 1_700_000_999L,
      urgent = false,
    )

    val id1 = IncomingDeliveryId.of(first)
    val id2 = IncomingDeliveryId.of(redelivered)
    assertTrue(id1.startsWith("envelope:"))
    assertEquals(id1, id2)
  }

  @Test
  fun distinctEnvelopesProduceDistinctFallbackIds() {
    val base = Envelope(
      type = Envelope.Type.DOUBLE_RATCHET,
      sourceServiceId = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
      sourceDeviceId = 1,
      clientTimestamp = 1_700_000_000L,
      content = byteArrayOf(1, 2, 3).toByteString(),
    )
    val differentContent = base.copy(content = byteArrayOf(1, 2, 4).toByteString())
    val differentTimestamp = base.copy(clientTimestamp = 1_700_000_001L)

    assertNotEquals(IncomingDeliveryId.of(base), IncomingDeliveryId.of(differentContent))
    assertNotEquals(IncomingDeliveryId.of(base), IncomingDeliveryId.of(differentTimestamp))
  }
}
