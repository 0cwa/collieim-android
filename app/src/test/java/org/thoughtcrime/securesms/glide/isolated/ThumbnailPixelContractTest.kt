/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.glide.isolated

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbnailPixelContractTest {
  @Test
  fun acceptsBoundedJpegAndPngReplies() {
    assertTrue(ThumbnailPixelContract.isValid(80, 60, 320, 80 * 60 * 4, "image/jpeg", 100, 100))
    assertTrue(ThumbnailPixelContract.isValid(80, 60, 320, 80 * 60 * 4, "image/png", 100, 100))
  }

  @Test
  fun rejectsInvalidDimensionsStrideLengthAndFormat() {
    assertFalse(ThumbnailPixelContract.isValid(0, 60, 0, 0, "image/jpeg", 100, 100))
    assertFalse(ThumbnailPixelContract.isValid(80, 60, 319, 80 * 60 * 4, "image/jpeg", 100, 100))
    assertFalse(ThumbnailPixelContract.isValid(80, 60, 320, 1, "image/jpeg", 100, 100))
    assertFalse(ThumbnailPixelContract.isValid(80, 60, 320, 80 * 60 * 4, "image/webp", 100, 100))
  }

  @Test
  fun rejectsWorkerOutputLargerThanRequestOrPixelLimit() {
    assertFalse(ThumbnailPixelContract.isValid(101, 60, 404, 101 * 60 * 4, "image/jpeg", 100, 100))
    assertFalse(ThumbnailPixelContract.isValid(1024, 513, 4096, 1024 * 513 * 4, "image/png", 2048, 2048))
    assertFalse(ThumbnailPixelContract.isValid(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, "image/jpeg", Int.MAX_VALUE, Int.MAX_VALUE))
  }

  @Test
  fun acceptsOnlyTheAdvertisedSignature() {
    val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xd9.toByte())
    val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
    assertTrue(ThumbnailEncodingContract.hasSignature(jpeg, "image/jpeg"))
    assertTrue(ThumbnailEncodingContract.hasSignature(png, "image/png"))
    assertFalse(ThumbnailEncodingContract.hasSignature(png, "image/jpeg"))
    assertFalse(ThumbnailEncodingContract.hasSignature(jpeg, "image/png"))
    assertFalse(ThumbnailEncodingContract.hasSignature(jpeg.copyOf(2), "image/jpeg"))
  }

  @Test
  fun rejectsTruncatedJpegAndPngContainers() {
    assertTrue(ThumbnailEncodingContract.isComplete(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xd9.toByte()), "image/jpeg"))
    assertFalse(ThumbnailEncodingContract.isComplete(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte()), "image/jpeg"))
    assertTrue(ThumbnailEncodingContract.isComplete(byteArrayOf(0, 0, 0, 0, 0x49, 0x45, 0x4e, 0x44.toByte(), 0xae.toByte(), 0x42, 0x60, 0x82.toByte()), "image/png"))
    assertFalse(ThumbnailEncodingContract.isComplete(byteArrayOf(0, 0, 0, 0, 0x49, 0x45, 0x4e, 0x44.toByte()), "image/png"))
  }
}
