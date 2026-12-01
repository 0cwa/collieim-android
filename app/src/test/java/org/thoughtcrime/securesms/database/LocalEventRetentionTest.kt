/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import org.junit.Assert.assertEquals
import org.junit.Test

class LocalEventRetentionTest {
  @Test
  fun `timer change uses the announced duration and timer off uses the former duration`() {
    val type = MessageTypes.BASE_INBOX_TYPE or MessageTypes.EXPIRATION_TIMER_UPDATE_BIT
    assertEquals(6_000, LocalEventRetention.deadline(type, 5_000, 30, 1_000, expireTimerNotices = true))
    assertEquals(31_000, LocalEventRetention.deadline(type, 0, 30, 1_000, expireTimerNotices = true))
    assertEquals(0, LocalEventRetention.deadline(type, 0, 0, 1_000, expireTimerNotices = true))
  }

  @Test
  fun `only events inherit the chat timer`() {
    val group = MessageTypes.BASE_INBOX_TYPE or MessageTypes.GROUP_UPDATE_BIT
    assertEquals(31_000, LocalEventRetention.deadline(group, 0, 30, 1_000))
    assertEquals(0, LocalEventRetention.deadline(group, 0, 0, 1_000))
    assertEquals(0, LocalEventRetention.deadline(MessageTypes.BASE_INBOX_TYPE, 0, 30, 1_000))
  }

  @Test
  fun `timer notices are kept by default and mixed group rows stay intact`() {
    val timer = MessageTypes.BASE_INBOX_TYPE or MessageTypes.EXPIRATION_TIMER_UPDATE_BIT
    val group = MessageTypes.BASE_INBOX_TYPE or MessageTypes.GROUP_UPDATE_BIT
    assertEquals(0, LocalEventRetention.deadline(timer, 5_000, 30, 1_000))
    assertEquals(0, LocalEventRetention.deadline(group, 0, 30, 1_000, groupTimerMillis = 0))
    assertEquals(31_000, LocalEventRetention.deadline(group, 0, 30, 1_000, expireTimerNotices = true, groupTimerMillis = 0))
    assertEquals(0, LocalEventRetention.deadline(group, 0, 30, 1_000, expireTimerNotices = true, groupTimerMillis = 0, mixedGroupUpdate = true))
  }
}
