/*
 * Copyright 2026 0cwa
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.translation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.signal.core.util.Hex
import java.security.MessageDigest

class CollieglotIdentityTest {
  @Test
  fun acceptsOnlyTheApprovedSingletonCurrentSigner() {
    val originallyApproved = byteArrayOf(1, 2, 3)
    val rotatedSigner = byteArrayOf(4, 5, 6)
    val approved = Hex.toStringCondensed(MessageDigest.getInstance("SHA-256").digest(originallyApproved))

    assertTrue(matchesApprovedCurrentSigner(approved, false, listOf(originallyApproved)))
    assertFalse(matchesApprovedCurrentSigner(approved, false, null))
    assertFalse(matchesApprovedCurrentSigner("", false, listOf(originallyApproved)))
    assertFalse(matchesApprovedCurrentSigner(approved, false, listOf(rotatedSigner)))
    assertFalse(matchesApprovedCurrentSigner(approved, true, listOf(originallyApproved, rotatedSigner)))
    assertFalse(matchesApprovedCurrentSigner(approved, false, listOf(originallyApproved, rotatedSigner)))
  }
}
