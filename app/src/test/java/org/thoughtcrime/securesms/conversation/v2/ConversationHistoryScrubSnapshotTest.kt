package org.thoughtcrime.securesms.conversation.v2

import org.junit.Assert.assertEquals
import org.junit.Test

class ConversationHistoryScrubSnapshotTest {

  @Test
  fun timestampAtMapsTrackEndpointsAndMidpoint() {
    val snapshot = ConversationHistoryScrubSnapshot(oldestTimestamp = 1_000L, newestTimestamp = 9_000L)

    assertEquals(1_000L, snapshot.timestampAt(0f))
    assertEquals(5_000L, snapshot.timestampAt(0.5f))
    assertEquals(9_000L, snapshot.timestampAt(1f))
  }

  @Test
  fun timestampAtClampsOutOfRangeFractions() {
    val snapshot = ConversationHistoryScrubSnapshot(oldestTimestamp = 1_000L, newestTimestamp = 9_000L)

    assertEquals(1_000L, snapshot.timestampAt(-1f))
    assertEquals(9_000L, snapshot.timestampAt(2f))
  }

  @Test
  fun snapshotKeepsOriginalBoundsForTheGesture() {
    val snapshot = ConversationHistoryScrubSnapshot(oldestTimestamp = 1_000L, newestTimestamp = 9_000L)
    val changedRange = ConversationHistoryScrubSnapshot(oldestTimestamp = 2_000L, newestTimestamp = 10_000L)

    assertEquals(5_000L, snapshot.timestampAt(0.5f))
    assertEquals(6_000L, changedRange.timestampAt(0.5f))
  }
}
