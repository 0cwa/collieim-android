package org.thoughtcrime.securesms.stickers

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.whispersystems.signalservice.api.crypto.AttachmentCipherInputStream
import org.whispersystems.signalservice.internal.sticker.Pack
import java.io.IOException

class StickerPackCreatorTest {
  private val creator = StickerPackCreator()
  private val sticker = StickerPackCreator.StickerInput(
    data = pngHeader + byteArrayOf(1, 2, 3),
    contentType = "image/png",
    emoji = "🐕"
  )

  @Test
  fun `prepared pack uses first sticker as cover and Signal sticker encryption format`() {
    val prepared = creator.prepare("Pack title", "Artist", listOf(sticker))

    assertEquals(32, prepared.packKey.size)
    assertEquals(1, prepared.encryptedStickers.size)
    val manifestBytes = AttachmentCipherInputStream.createForStickerData(prepared.encryptedManifest, prepared.packKey)
      .use { it.readBytes() }
    val manifest = Pack.ADAPTER.decode(manifestBytes)

    assertEquals("Pack title", manifest.title)
    assertEquals("Artist", manifest.author)
    assertEquals(0, manifest.cover!!.id)
    assertEquals(0, manifest.stickers.single().id)
    assertEquals("🐕", manifest.stickers.single().emoji)
    assertTrue(prepared.encryptedStickers.single().size > sticker.data.size)
  }

  @Test
  fun `rejects unsupported image signatures and official sticker policy limits`() {
    assertThrows(IllegalArgumentException::class.java) {
      creator.prepare("Pack", "Artist", listOf(sticker.copy(data = byteArrayOf(1, 2, 3))))
    }
    assertThrows(IllegalArgumentException::class.java) {
      creator.prepare("Pack", "Artist", listOf(sticker.copy(data = pngHeader + ByteArray(StickerPackCreator.MAX_STICKER_BYTES))))
    }
    assertThrows(IllegalArgumentException::class.java) {
      creator.prepare("Pack", "Artist", List(StickerPackCreator.MAX_STICKERS + 1) { sticker })
    }
  }

  @Test
  fun `rejects animation chunks in PNG and WebP`() {
    val apng = pngHeader + byteArrayOf(0, 0, 0, 8) + "acTL".encodeToByteArray() + ByteArray(12)
    val webp = "RIFF".encodeToByteArray() + byteArrayOf(18, 0, 0, 0) +
      "WEBPANIM".encodeToByteArray() + byteArrayOf(6, 0, 0, 0) + ByteArray(6)

    assertThrows(IllegalArgumentException::class.java) {
      creator.prepare("Pack", "Artist", listOf(sticker.copy(data = apng)))
    }
    assertThrows(IllegalArgumentException::class.java) {
      creator.prepare("Pack", "Artist", listOf(sticker.copy(data = webp, contentType = "image/webp")))
    }
  }

  @Test
  fun `propagates offline CDN upload failures`() = runTest {
    val transport = object : StickerPackCreator.UploadTransport<String> {
      override suspend fun getUploadForms(stickerCount: Int) =
        StickerPackCreator.UploadForms("00", "manifest", listOf("sticker"))

      override suspend fun upload(form: String, encryptedData: ByteArray) {
        throw IOException("offline CDN")
      }
    }

    try {
      creator.create("Pack", "Artist", listOf(sticker), transport)
      throw AssertionError("Expected the upload error to propagate")
    } catch (expected: IOException) {
      assertEquals("offline CDN", expected.message)
    }
  }

  @Test
  fun `rejects incomplete upload form sets before uploading anything`() = runTest {
    var uploadCount = 0
    val transport = object : StickerPackCreator.UploadTransport<String> {
      override suspend fun getUploadForms(stickerCount: Int) =
        StickerPackCreator.UploadForms("00", "manifest", emptyList())

      override suspend fun upload(form: String, encryptedData: ByteArray) {
        uploadCount++
      }
    }

    try {
      creator.create("Pack", "Artist", listOf(sticker), transport)
      throw AssertionError("Expected incomplete upload forms to be rejected")
    } catch (expected: IOException) {
      assertTrue(expected.message!!.contains("incomplete upload form set"))
    }
    assertEquals(0, uploadCount)
  }

  @Test
  fun `does not return a created pack when a later sticker upload fails`() = runTest {
    val attemptedForms = mutableListOf<String>()
    val transport = object : StickerPackCreator.UploadTransport<String> {
      override suspend fun getUploadForms(stickerCount: Int) = StickerPackCreator.UploadForms(
        "00", "manifest", listOf("sticker-1", "sticker-2")
      )

      override suspend fun upload(form: String, encryptedData: ByteArray) {
        attemptedForms += form
        if (form == "sticker-2") throw IOException("offline CDN")
      }
    }

    try {
      creator.create("Pack", "Artist", listOf(sticker, sticker), transport)
      throw AssertionError("Expected the partial upload error to propagate")
    } catch (expected: IOException) {
      assertEquals("offline CDN", expected.message)
    }
    assertEquals(listOf("manifest", "sticker-1", "sticker-2"), attemptedForms)
  }

  @Test
  fun `duplicate images retain both sticker IDs and reuse sticker zero as the cover`() = runTest {
    val uploads = linkedMapOf<String, ByteArray>()
    val transport = object : StickerPackCreator.UploadTransport<String> {
      override suspend fun getUploadForms(stickerCount: Int): StickerPackCreator.UploadForms<String> {
        assertEquals(2, stickerCount)
        return StickerPackCreator.UploadForms("00", "manifest", listOf("sticker-0", "sticker-1"))
      }

      override suspend fun upload(form: String, encryptedData: ByteArray) {
        uploads[form] = encryptedData
      }
    }

    val duplicate = sticker.copy(emoji = "🐈")
    val pack = creator.create("Pack", "Artist", listOf(sticker, duplicate), transport)
    assertEquals(listOf("manifest", "sticker-0", "sticker-1"), uploads.keys.toList())

    fun decrypt(form: String): ByteArray =
      AttachmentCipherInputStream.createForStickerData(uploads.getValue(form), pack.packKey).use { it.readBytes() }

    val manifest = Pack.ADAPTER.decode(decrypt("manifest"))
    assertEquals(manifest.stickers[0], manifest.cover)
    assertEquals(listOf(0, 1), manifest.stickers.map { it.id })
    assertEquals(listOf(sticker.emoji, duplicate.emoji), manifest.stickers.map { it.emoji })
    assertTrue(sticker.data.contentEquals(decrypt("sticker-0")))
    assertTrue(duplicate.data.contentEquals(decrypt("sticker-1")))
  }

  private companion object {
    val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
  }
}
