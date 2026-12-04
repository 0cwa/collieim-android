/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.glide.isolated

/** Host-side validation rules for the worker's untrusted raw-pixel reply. */
internal object ThumbnailPixelContract {
  private const val MAX_OUTPUT_PIXELS = 512 * 1024L
  private val supportedMimeTypes = setOf("image/jpeg", "image/png")

  fun isValid(
    width: Int,
    height: Int,
    rowBytes: Int,
    byteCount: Int,
    mimeType: String?,
    requestedWidth: Int,
    requestedHeight: Int
  ): Boolean {
    val pixelCount = width.toLong() * height.toLong()
    return width > 0 && height > 0 &&
      width <= requestedWidth && height <= requestedHeight &&
      pixelCount <= MAX_OUTPUT_PIXELS &&
      rowBytes.toLong() == width.toLong() * 4L &&
      byteCount.toLong() == pixelCount * 4L &&
      mimeType in supportedMimeTypes
  }
}

internal object ThumbnailEncodingContract {
  private val jpegSignature = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())
  private val pngSignature = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
  private val pngEnd = byteArrayOf(0, 0, 0, 0, 0x49, 0x45, 0x4e, 0x44.toByte(), 0xae.toByte(), 0x42, 0x60, 0x82.toByte())

  fun hasSignature(bytes: ByteArray, mimeType: String?): Boolean {
    val signature = when (mimeType) {
      "image/jpeg" -> jpegSignature
      "image/png" -> pngSignature
      else -> return false
    }
    return bytes.size >= signature.size && signature.indices.all { i -> bytes[i] == signature[i] }
  }

  fun isComplete(bytes: ByteArray, mimeType: String?): Boolean = when (mimeType) {
    "image/jpeg" -> bytes.size >= 4 && bytes[bytes.lastIndex - 1] == 0xff.toByte() && bytes.last() == 0xd9.toByte()
    "image/png" -> bytes.size >= pngEnd.size && pngEnd.indices.all { i -> bytes[bytes.size - pngEnd.size + i] == pngEnd[i] }
    else -> false
  }
}
