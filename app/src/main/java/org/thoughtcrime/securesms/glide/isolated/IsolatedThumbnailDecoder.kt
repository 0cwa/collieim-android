/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.glide.isolated

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.net.Uri
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import org.signal.core.util.PartAuthorityUris
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.mms.PartAuthority
import org.thoughtcrime.securesms.mms.PartUriParser
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Host adapter: decrypts through the existing attachment layer and exchanges only bounded bytes/pixels. */
class IsolatedThumbnailDecoder(private val context: Context) {
  companion object {
    private const val MAX_INPUT_BYTES = 12L * 1024 * 1024
    private const val BIND_TIMEOUT_MS = 5_000L
    private const val DECODE_TIMEOUT_MS = 8_000L

    private val activeRequest = Semaphore(1)
    private val activePipes = AtomicReference<Array<ParcelFileDescriptor>?>()

    private val activePixels = AtomicReference<ParcelFileDescriptor?>()

    @JvmStatic
    fun closeActiveTransfer() {
      activePipes.getAndSet(null)?.forEach { runCatching { it.close() } }
      runCatching { activePixels.getAndSet(null)?.close() }
    }
    private val inputWriter = boundedExecutor("thumbnail-input", 1)
    private val binderCallPending = AtomicBoolean(false)
    private val binderCalls = boundedExecutor("thumbnail-ipc", 1)
    private val pixelReaders = boundedExecutor("thumbnail-pixels", 1)

    private fun boundedExecutor(name: String, queueSize: Int) = ThreadPoolExecutor(
      1,
      1,
      0,
      TimeUnit.MILLISECONDS,
      ArrayBlockingQueue(queueSize),
      { task -> Thread(task, name).apply { isDaemon = true } },
      ThreadPoolExecutor.AbortPolicy()
    )
  }

  @Throws(IOException::class)
  fun decode(model: IsolatedThumbnailModel, isCancelled: () -> Boolean): Bitmap {
    if (!activeRequest.tryAcquire(DECODE_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
      throw IOException("Isolated thumbnail worker is busy")
    }

    var bound = false
    var connection: DecoderConnection? = null
    var inputPipe: Array<ParcelFileDescriptor>? = null
    var inputWriterFuture: Future<*>? = null
    var result: BitmapDecodeResult? = null
    val decode = CompletableFuture<BitmapDecodeResult>()
    val stopInput = AtomicBoolean(false)
    val inputStream = AtomicReference<InputStream?>()
    try {
      if (isCancelled()) throw IOException("Thumbnail request cancelled")
      if (binderCallPending.get()) throw IOException("Previous isolated thumbnail call is still ending")
      val uri = model.source.uri
      if (!PartAuthority.isLocalUri(uri)) throw IOException("Isolated thumbnail accepts local attachment content only")

      val pipe = ParcelFileDescriptor.createPipe()
      inputPipe = pipe
      activePipes.set(pipe)
      if (isCancelled()) throw IOException("Thumbnail request cancelled")
      inputWriterFuture = inputWriter.submit {
        if (stopInput.get() || isCancelled()) throw IOException("Thumbnail request cancelled")
        val input = openAttachmentStream(uri)
        if (stopInput.get() || isCancelled()) {
          input.close()
          throw IOException("Thumbnail request cancelled")
        }
        inputStream.set(input)
        try {
          input.use { stream ->
            ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { output ->
              val buffer = ByteArray(16 * 1024)
              try {
                var total = 0L
                while (true) {
                  if (stopInput.get() || isCancelled()) throw IOException("Thumbnail request cancelled")
                  val count = stream.read(buffer)
                  if (count < 0) break
                  if (stopInput.get() || isCancelled()) throw IOException("Thumbnail request cancelled")
                  total += count
                  if (total > MAX_INPUT_BYTES) throw IOException("Thumbnail input exceeds byte limit")
                  output.write(buffer, 0, count)
                }
              } finally {
                buffer.fill(0)
              }
            }
          }
        } finally {
          inputStream.compareAndSet(input, null)
        }
      }

      val decoderConnection = DecoderConnection()
      connection = decoderConnection
      val intent = Intent(context, IsolatedThumbnailService::class.java)
      bound = context.bindService(intent, decoderConnection, Context.BIND_AUTO_CREATE)
      if (!bound) throw IOException("Unable to bind isolated thumbnail worker")
      val bindDeadline = SystemClock.elapsedRealtime() + BIND_TIMEOUT_MS
      while (true) {
        val remaining = remainingTime(bindDeadline, isCancelled)
        if (decoderConnection.connected.await(minOf(100L, remaining), TimeUnit.MILLISECONDS)) break
      }
      if (isCancelled()) throw IOException("Thumbnail request cancelled")

      val binder = decoderConnection.decoder ?: throw IOException("Isolated thumbnail worker disconnected")
      binderCallPending.set(true)
      try {
        binderCalls.execute {
          try {
            val reply = binder.decode(pipe[0], model.maxWidth, model.maxHeight, model.source.contentType)
            activePixels.set(reply.pixels)
            if (stopInput.get() || isCancelled() || !decode.complete(reply)) {
              activePixels.compareAndSet(reply.pixels, null)
              runCatching { reply.pixels?.close() }
              decode.completeExceptionally(IOException("Thumbnail request cancelled"))
            }
          } catch (e: Exception) {
            decode.completeExceptionally(e)
          } finally {
            binderCallPending.set(false)
          }
        }
      } catch (e: RuntimeException) {
        binderCallPending.set(false)
        throw e
      }
      val deadline = SystemClock.elapsedRealtime() + DECODE_TIMEOUT_MS
      while (result == null) {
        if (isCancelled()) {
          throw IOException("Thumbnail request cancelled")
        }
        val remaining = deadline - SystemClock.elapsedRealtime()
        if (remaining <= 0) {
          throw IOException("Isolated thumbnail decode timed out")
        }
        try {
          result = decode.get(minOf(100L, remaining), TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
          // Check cancellation and the overall request deadline between bounded waits.
        } catch (e: ExecutionException) {
          throw IOException("Isolated thumbnail decode failed", e.cause ?: e)
        }
      }
      while (true) {
        val remaining = remainingTime(deadline, isCancelled)
        try {
          inputWriterFuture.get(minOf(100L, remaining), TimeUnit.MILLISECONDS)
          break
        } catch (_: TimeoutException) {
          // Recheck cancellation while the trusted stream is being read.
        }
      }
      if (isCancelled()) throw IOException("Thumbnail request cancelled")

      val response = requireNotNull(result)
      if (isCancelled()) throw IOException("Thumbnail request cancelled")
      val pixelRead = pixelReaders.submit<Bitmap> { copyValidatedPixels(response, model, isCancelled) }
      try {
        while (true) {
          if (isCancelled()) throw IOException("Thumbnail request cancelled")
          val remaining = deadline - SystemClock.elapsedRealtime()
          if (remaining <= 0) throw IOException("Timed out reading isolated thumbnail pixels")
          try {
            return pixelRead.get(minOf(100L, remaining), TimeUnit.MILLISECONDS)
          } catch (_: TimeoutException) {
            // Recheck cancellation while the worker is writing pixels.
          }
        }
      } finally {
        pixelRead.cancel(true)
      }
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      throw IOException("Isolated thumbnail request interrupted", e)
    } catch (e: ExecutionException) {
      throw IOException("Unable to supply thumbnail bytes", e.cause ?: e)
    } catch (e: TimeoutException) {
      throw IOException("Timed out supplying thumbnail bytes", e)
    } finally {
      stopInput.set(true)
      activePipes.compareAndSet(inputPipe, null)
      runCatching { activePixels.getAndSet(null)?.close() }
      runCatching { inputStream.getAndSet(null)?.close() }
      runCatching { inputWriterFuture?.cancel(true) }
      runCatching { inputPipe?.get(0)?.close() }
      runCatching { inputPipe?.get(1)?.close() }
      // A synchronous Binder call can still return after the request has timed out.
      // Either abandon the pending reply or close the descriptor that already arrived.
      if (!decode.cancel(false)) {
        decode.whenComplete { reply, _ -> runCatching { reply?.pixels?.close() } }
      }
      connection?.let { boundConnection ->
        if (bound) runCatching { context.unbindService(boundConnection) }
      }
      activeRequest.release()
    }
  }

  private fun remainingTime(deadline: Long, isCancelled: () -> Boolean): Long {
    if (isCancelled()) throw IOException("Thumbnail request cancelled")
    val remaining = deadline - SystemClock.elapsedRealtime()
    if (remaining <= 0) throw IOException("Isolated thumbnail request timed out")
    return remaining
  }

  private fun openAttachmentStream(uri: Uri): InputStream {
    val segments = uri.pathSegments
    if (uri.scheme == "content" && uri.authority == PartAuthorityUris.authority && segments.size == 2) {
      val attachmentId = PartUriParser(uri).partId
      return when (segments[0]) {
        PartAuthorityUris.PATH_PART -> SignalDatabase.attachments.getAttachmentStream(attachmentId, 0)
        PartAuthorityUris.PATH_THUMBNAIL -> SignalDatabase.attachments.getAttachmentThumbnailStream(attachmentId, 0)
        else -> throw IOException("Unsupported attachment URI")
      }
    }

    val blobs = AppDependencies.blobs
    if (blobs.isAuthority(uri)) return blobs.getStream(context, uri)

    throw IOException("Unsupported local attachment URI")
  }

  private fun copyValidatedPixels(result: BitmapDecodeResult, model: IsolatedThumbnailModel, isCancelled: () -> Boolean): Bitmap {
    val width = result.width
    val height = result.height
    if (result.pixels == null || result.mimeType != model.source.contentType || !ThumbnailPixelContract.isValid(
        width,
        height,
        result.rowBytes,
        result.byteCount,
        result.mimeType,
        model.maxWidth,
        model.maxHeight
      )
    ) {
      throw IOException("Isolated thumbnail worker returned invalid metadata")
    }

    val bytes = ByteArray(result.byteCount)
    val argb = IntArray(width * height)
    try {
      DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(result.pixels)).use { input ->
        input.readFully(bytes)
        if (input.read() != -1) throw IOException("Isolated thumbnail worker returned extra pixel data")
      }

      if (isCancelled() || Thread.currentThread().isInterrupted) {
        throw IOException("Thumbnail request cancelled")
      }
      ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).asIntBuffer().get(argb)
      val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
      try {
        bitmap.setPixels(argb, 0, width, 0, 0, width, height)
        return bitmap
      } catch (e: Exception) {
        bitmap.recycle()
        throw e
      }
    } finally {
      bytes.fill(0)
      argb.fill(0)
    }
  }

  private class DecoderConnection : ServiceConnection {
    val connected = CountDownLatch(1)
    @Volatile var decoder: IIsolatedThumbnailDecoder? = null

    override fun onServiceConnected(name: ComponentName, service: IBinder) {
      decoder = IIsolatedThumbnailDecoder.Stub.asInterface(service)
      connected.countDown()
    }

    override fun onServiceDisconnected(name: ComponentName) {
      decoder = null
      connected.countDown()
    }
  }
}
