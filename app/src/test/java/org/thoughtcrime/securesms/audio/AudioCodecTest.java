package org.thoughtcrime.securesms.audio;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public final class AudioCodecTest {

  @Test
  public void inputTimestampsContinueFromCapturedSamplesAcrossPause() {
    AudioCodec.PresentationTimestamp timestamp = new AudioCodec.PresentationTimestamp();

    assertEquals(0L, timestamp.nextTimestampUs(4096));
    assertEquals(46_439L, timestamp.currentTimestampUs());

    // Pausing does not queue input, so it does not advance the codec's sample clock.
    assertEquals(46_439L, timestamp.currentTimestampUs());
    assertEquals(46_439L, timestamp.nextTimestampUs(4096));
    assertEquals(92_879L, timestamp.currentTimestampUs());
  }
}
