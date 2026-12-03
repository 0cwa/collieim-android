/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.glide.isolated

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.os.Binder
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.RemoteException
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/** Isolated decoder for one bounded incoming JPEG/PNG thumbnail request. */
class IsolatedThumbnailService : Service() {
  companion object {
    private const val MAX_INPUT_BYTES = 12 * 1024 * 1024
    private const val MAX_SOURCE_PIXELS = 100_000_000L
    private const val MAX_OUTPUT_PIXELS = 512 * 1024L
    private const val MAX_TARGET_DIMENSION = 2048

    private val requestSlot = Semaphore(1)
    private val outputWriter = ThreadPoolExecutor(
      1,
      1,
      0,
      TimeUnit.MILLISECONDS,
      ArrayBlockingQueue(1),
      { task -> Thread(task, "isolated-thumbnail-output").apply { isDaemon = true } },
      ThreadPoolExecutor.AbortPolicy()
    )
  }

  private val binder = object : IIsolatedThumbnailDecoder.Stub() {
    @Throws(RemoteException::class)
    override fun decode(
      input: ParcelFileDescriptor,
      maxWidth: Int,
      maxHeight: Int,
      advertisedContentType: String?
    ): BitmapDecodeResult {
      try {
        enforceHostCaller()
      } catch (e: RuntimeException) {
        runCatching { input.close() }
        throw e
      }
      if (!requestSlot.tryAcquire()) {
        runCatching { input.close() }
        throw IllegalStateException("Thumbnail worker is busy")
      }

      try {
        return decodeBounded(input, maxWidth, maxHeight, advertisedContentType)
      } finally {
        runCatching { input.close() }
        requestSlot.release()
      }
    }
  }

  private val mainHandler = Handler(Looper.getMainLooper())
  private var pendingWorkerExit: Runnable? = null

  override fun onBind(intent: Intent?) = binder.also {
    pendingWorkerExit?.let(mainHandler::removeCallbacks)
    pendingWorkerExit = null
  }

  override fun onUnbind(intent: Intent?): Boolean {
    // Drop decoder/native allocations promptly after the host releases the one-request binding.
    lateinit var exit: Runnable
    exit = Runnable {
      if (pendingWorkerExit === exit) Process.killProcess(Process.myPid())
    }
    pendingWorkerExit = exit
    mainHandler.postDelayed(exit, 100)
    return true
  }

  override fun onRebind(intent: Intent?) {
    pendingWorkerExit?.let(mainHandler::removeCallbacks)
    pendingWorkerExit = null
  }

  private fun enforceHostCaller() {
    if (Binder.getCallingUid() != applicationInfo.uid) {
      throw SecurityException("Only the owning application may request a thumbnail")
    }
  }

  private fun decodeBounded(
    input: ParcelFileDescriptor,
    maxWidth: Int,
    maxHeight: Int,
    advertisedContentType: String?
  ): BitmapDecodeResult {
    require(maxWidth in 1..MAX_TARGET_DIMENSION && maxHeight in 1..MAX_TARGET_DIMENSION) {
      "Invalid thumbnail target"
    }

    val encoded = readBounded(input)
    var decoded: Bitmap? = null
    var oriented: Bitmap? = null
    var output: Bitmap? = null
    try {
      require(ThumbnailEncodingContract.hasSignature(encoded, advertisedContentType)) { "Image type does not match metadata" }
      require(ThumbnailEncodingContract.isComplete(encoded, advertisedContentType)) { "Truncated image content" }

      val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      BitmapFactory.decodeByteArray(encoded, 0, encoded.size, bounds)
      val actualMimeType = bounds.outMimeType
      require(actualMimeType != null && actualMimeType == advertisedContentType) { "Unexpected decoder image type" }
      require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Invalid image dimensions" }
      require(bounds.outWidth.toLong() * bounds.outHeight.toLong() <= MAX_SOURCE_PIXELS) { "Image dimensions exceed limit" }

      val orientation = ExifInterface(ByteArrayInputStream(encoded))
        .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
      val swapsAxes = orientation in ExifInterface.ORIENTATION_TRANSPOSE..ExifInterface.ORIENTATION_ROTATE_270
      val sampleSize = if (swapsAxes) {
        sampleSize(bounds.outHeight, bounds.outWidth, maxWidth, maxHeight)
      } else {
        sampleSize(bounds.outWidth, bounds.outHeight, maxWidth, maxHeight)
      }
      decoded = BitmapFactory.decodeByteArray(encoded, 0, encoded.size, BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.ARGB_8888
        inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        inScaled = false
      }) ?: throw IllegalArgumentException("Unable to decode image")

      val matrix = orientationMatrix(orientation)
      oriented = if (matrix.isIdentity) decoded else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)

      val scale = min(1f, min(maxWidth.toFloat() / oriented.width, maxHeight.toFloat() / oriented.height))
      val pixelCapScale = min(1f, kotlin.math.sqrt(MAX_OUTPUT_PIXELS.toDouble() / (oriented.width.toLong() * oriented.height.toLong())).toFloat())
      val finalScale = min(scale, pixelCapScale)
      val outputWidth = max(1, (oriented.width * finalScale).toInt())
      val outputHeight = max(1, (oriented.height * finalScale).toInt())
      require(outputWidth.toLong() * outputHeight.toLong() <= MAX_OUTPUT_PIXELS) { "Thumbnail dimensions exceed limit" }

      output = Bitmap.createBitmap(outputWidth, outputHeight, Bitmap.Config.ARGB_8888, true, ColorSpace.get(ColorSpace.Named.SRGB))
      output.setHasAlpha(oriented.hasAlpha())
      Canvas(output).drawBitmap(oriented, null, Rect(0, 0, outputWidth, outputHeight), Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG))

      val byteCount = Math.multiplyExact(Math.multiplyExact(outputWidth, outputHeight), 4)
      val ints = IntArray(Math.multiplyExact(outputWidth, outputHeight))
      output.getPixels(ints, 0, outputWidth, 0, 0, outputWidth, outputHeight)
      val rawPixels = ByteBuffer.allocate(byteCount).order(ByteOrder.BIG_ENDIAN).apply {
        ints.forEach(::putInt)
      }.array()
      ints.fill(0)

      val pipe = ParcelFileDescriptor.createPipe()
      try {
        outputWriter.execute {
          try {
            ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { stream -> stream.write(rawPixels) }
          } catch (_: IOException) {
            // The host cancelled or closed the result pipe.
          } finally {
            rawPixels.fill(0)
          }
        }
      } catch (e: RuntimeException) {
        pipe.forEach { runCatching { it.close() } }
        rawPixels.fill(0)
        throw e
      }

      return BitmapDecodeResult(outputWidth, outputHeight, outputWidth * 4, byteCount, actualMimeType, pipe[0])
    } finally {
      encoded.fill(0)
      decoded?.takeIf { it !== output }?.recycle()
      oriented?.takeIf { it !== decoded && it !== output }?.recycle()
      output?.recycle()
    }
  }

  private fun readBounded(input: ParcelFileDescriptor): ByteArray {
    ParcelFileDescriptor.AutoCloseInputStream(input).use { stream ->
      val bytes = ClearableByteArrayOutputStream()
      val buffer = ByteArray(16 * 1024)
      try {
        while (true) {
          val remaining = MAX_INPUT_BYTES - bytes.size()
          val count = stream.read(buffer, 0, min(buffer.size, remaining + 1))
          if (count < 0) break
          require(bytes.size() + count <= MAX_INPUT_BYTES) { "Image input exceeds byte limit" }
          bytes.write(buffer, 0, count)
        }
        return bytes.toByteArray()
      } finally {
        bytes.clear()
        buffer.fill(0)
      }
    }
  }

  private class ClearableByteArrayOutputStream : ByteArrayOutputStream() {
    fun clear() {
      buf.fill(0)
      reset()
    }
  }

  private fun sampleSize(width: Int, height: Int, maxWidth: Int, maxHeight: Int): Int {
    var sample = 1
    while (width / sample > maxWidth * 2 || height / sample > maxHeight * 2 ||
      (width.toLong() / sample) * (height.toLong() / sample) > MAX_OUTPUT_PIXELS * 4
    ) {
      sample = Math.multiplyExact(sample, 2)
    }
    return sample
  }

  private fun orientationMatrix(orientation: Int): Matrix = Matrix().apply {
    when (orientation) {
      ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
      ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
      ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
      ExifInterface.ORIENTATION_TRANSPOSE -> {
        setRotate(90f)
        postScale(-1f, 1f)
      }
      ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
      ExifInterface.ORIENTATION_TRANSVERSE -> {
        setRotate(270f)
        postScale(-1f, 1f)
      }
      ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(270f)
    }
  }
}
