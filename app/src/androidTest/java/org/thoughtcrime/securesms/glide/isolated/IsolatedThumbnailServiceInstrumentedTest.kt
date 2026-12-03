package org.thoughtcrime.securesms.glide.isolated

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.IBinder
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.thoughtcrime.securesms.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class IsolatedThumbnailServiceInstrumentedTest {
  @Test(timeout = 15_000)
  fun pngProducesRawPixelsAndAdvertisedJpegIsRejected() {
    assumeTrue(BuildConfig.TRAILBLAZER_BETA)
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val connected = LinkedBlockingQueue<IBinder>(1)
    val connection = object : ServiceConnection {
      override fun onServiceConnected(name: ComponentName, service: IBinder) {
        connected.offer(service)
      }

      override fun onServiceDisconnected(name: ComponentName) = Unit
    }
    assertTrue(context.bindService(Intent(context, IsolatedThumbnailService::class.java), connection, Context.BIND_AUTO_CREATE))
    try {
      val binder = checkNotNull(connected.poll(5, TimeUnit.SECONDS)) { "Isolated worker did not bind" }
      val worker = IIsolatedThumbnailDecoder.Stub.asInterface(binder)
      val source = pngFixture()
      decode(worker, source, "image/png").let { result ->
        DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(result.pixels)).use { pixels ->
          assertEquals(2, result.width)
          assertEquals(2, result.height)
          assertEquals(8, result.rowBytes)
          assertEquals(16, result.byteCount)
          assertEquals("image/png", result.mimeType)
          repeat(4) { assertEquals(0x80ff00ff.toInt(), pixels.readInt()) }
          assertEquals(-1, pixels.read())
        }
      }

      try {
        decode(worker, source, "image/jpeg").pixels.close()
        fail("PNG bytes were accepted as JPEG")
      } catch (_: IllegalArgumentException) {
        // The isolated worker rejected the advertised type.
      }
    } finally {
      context.unbindService(connection)
    }
  }

  private fun pngFixture(): ByteArray {
    val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
    try {
      bitmap.eraseColor(0x80ff00ff.toInt())
      return ByteArrayOutputStream().use { output ->
        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        output.toByteArray()
      }
    } finally {
      bitmap.recycle()
    }
  }

  private fun decode(worker: IIsolatedThumbnailDecoder, bytes: ByteArray, mimeType: String): BitmapDecodeResult {
    val (reader, writer) = ParcelFileDescriptor.createPipe()
    return reader.use {
      // The 2×2 fixture fits in the pipe without a concurrent writer.
      ParcelFileDescriptor.AutoCloseOutputStream(writer).use { output -> output.write(bytes) }
      worker.decode(reader, 2, 2, mimeType)
    }
  }
}
