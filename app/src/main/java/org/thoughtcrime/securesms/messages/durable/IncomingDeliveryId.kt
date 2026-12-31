/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messages.durable

import org.signal.core.util.UuidUtil
import org.whispersystems.signalservice.internal.push.Envelope

/** Stable across websocket connections. Scope is the owning account database. */
internal object IncomingDeliveryId {
  fun of(envelope: Envelope): String {
    val guid = UuidUtil.parseOrNull(envelope.serverGuidBinary) ?: UuidUtil.parseOrNull(envelope.serverGuid)
    if (guid != null && guid != UuidUtil.UNKNOWN_UUID) return "guid:$guid"

    // Only the envelope participates. Transport request IDs and delivery times change on retry.
    val stable = envelope.copy(serverGuid = null, serverGuidBinary = null, serverTimestamp = null, urgent = null)
    return "envelope:" + stable.encodeByteString().sha256().hex()
  }
}
