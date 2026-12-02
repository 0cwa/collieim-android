package org.thoughtcrime.securesms.stickers

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.thoughtcrime.securesms.database.model.StickerPackId
import org.thoughtcrime.securesms.database.model.StickerPackKey
import org.thoughtcrime.securesms.stickers.manage.StickerManagementRepository
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Reads user-selected still images and normalizes them to Signal's sticker dimensions and byte limit. */
object StillStickerPackImport {
  private const val MAX_SOURCE_BYTES = 20 * 1024 * 1024
  private const val MAX_DIMENSION = 512

  suspend fun readSticker(resolver: ContentResolver, uri: Uri, emoji: String): StickerPackCreator.StickerInput = withContext(Dispatchers.IO) {
    val source = resolver.openInputStream(uri)?.use { input ->
      val output = ByteArrayOutputStream()
      val buffer = ByteArray(8192)
      var total = 0
      while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        total += count
        if (total > MAX_SOURCE_BYTES) throw IOException("Selected image exceeds the input size limit")
        output.write(buffer, 0, count)
      }
      output.toByteArray()
    } ?: throw IOException("Could not read selected image")

    val contentType = when {
      StickerPackCreator.hasMatchingSignature(source, "image/png") -> "image/png"
      StickerPackCreator.hasMatchingSignature(source, "image/webp") -> "image/webp"
      else -> throw IOException("Selected image must be PNG or WebP")
    }
    if (StickerPackCreator.isAnimated(source, contentType)) throw IOException("Animated images are not supported")
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(source, 0, source.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth.toLong() * bounds.outHeight > 100_000_000L) {
      throw IOException("Selected image has invalid or excessive dimensions")
    }
    val largestDimension = maxOf(bounds.outWidth, bounds.outHeight)
    var sampleSize = 1
    while (largestDimension / (sampleSize * 2) >= MAX_DIMENSION) {
      sampleSize *= 2
    }
    val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    val bitmap = BitmapFactory.decodeByteArray(source, 0, source.size, decodeOptions) ?: throw IOException("Selected image is invalid")
    try {
      if (bitmap.width <= 0 || bitmap.height <= 0) throw IOException("Selected image has invalid dimensions")
      val scale = minOf(1f, MAX_DIMENSION.toFloat() / maxOf(bitmap.width, bitmap.height))
      val width = (bitmap.width * scale).toInt().coerceAtLeast(1)
      val height = (bitmap.height * scale).toInt().coerceAtLeast(1)
      val scaled = Bitmap.createScaledBitmap(bitmap, width, height, true)
      try {
        val output = ByteArrayOutputStream()
        if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, output) || output.size() > StickerPackCreator.MAX_STICKER_BYTES) {
          throw IOException("Selected image cannot fit the sticker size limit")
        }
        StickerPackCreator.StickerInput(output.toByteArray(), "image/png", emoji)
      } finally { if (scaled !== bitmap) scaled.recycle() }
    } finally { bitmap.recycle() }
  }

  /** Callable backend entry point; installation is queued only after a successful complete upload. */
  suspend fun <Form> publish(
    title: String,
    author: String,
    images: List<Pair<Uri, String>>,
    resolver: ContentResolver,
    creator: StickerPackCreator,
    transport: StickerPackCreator.UploadTransport<Form>
  ): StickerPackCreator.CreatedPack {
    require(images.size in 1..StickerPackCreator.MAX_STICKERS) {
      "Select between 1 and ${StickerPackCreator.MAX_STICKERS} sticker images"
    }
    val stickers = images.map { (uri, emoji) -> readSticker(resolver, uri, emoji) }
    val pack = creator.create(title, author, stickers, transport)
    StickerManagementRepository.installStickerPack(StickerPackId(pack.packId), StickerPackKey(pack.packKey.toHexString()), false)
    return pack
  }

  private fun ByteArray.toHexString(): String = joinToString("") { "%02x".format(it) }
}
