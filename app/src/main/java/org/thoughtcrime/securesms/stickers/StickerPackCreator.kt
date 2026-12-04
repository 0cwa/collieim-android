package org.thoughtcrime.securesms.stickers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.signal.libsignal.protocol.kdf.HKDF
import org.whispersystems.signalservice.internal.sticker.Pack
import java.io.IOException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Backend for creating a standard Signal still-image sticker pack. */
class StickerPackCreator(
  private val random: SecureRandom = SecureRandom()
) {
  companion object {
    const val MAX_STICKERS = 200
    const val MAX_STICKER_BYTES = 300 * 1024
    private const val PACK_KEY_BYTES = 32
    private const val AES_KEY_BYTES = 32
    private const val MAC_KEY_BYTES = 32
    private const val IV_BYTES = 16
    private const val PNG_CONTENT_TYPE = "image/png"
    private const val WEBP_CONTENT_TYPE = "image/webp"

    internal fun hasMatchingSignature(data: ByteArray, contentType: String): Boolean = when (contentType) {
      PNG_CONTENT_TYPE -> data.size >= 8 && data.copyOfRange(0, 8).contentEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))
      WEBP_CONTENT_TYPE -> data.size >= 12 &&
        data.copyOfRange(0, 4).contentEquals("RIFF".toByteArray(Charsets.US_ASCII)) &&
        data.copyOfRange(8, 12).contentEquals("WEBP".toByteArray(Charsets.US_ASCII))
      else -> false
    }

    internal fun isAnimated(data: ByteArray, contentType: String): Boolean {
      val png = contentType == PNG_CONTENT_TYPE
      val chunks = java.nio.ByteBuffer.wrap(data).order(if (png) java.nio.ByteOrder.BIG_ENDIAN else java.nio.ByteOrder.LITTLE_ENDIAN)
      chunks.position(if (png) 8 else 12)

      while (chunks.remaining() >= 8) {
        val typeOffset = chunks.position() + if (png) 4 else 0
        val lengthOffset = chunks.position() + if (png) 0 else 4
        val type = String(data, typeOffset, 4, Charsets.US_ASCII)
        if (type == "acTL" || type == "ANIM" || type == "ANMF") return true

        val length = Integer.toUnsignedLong(chunks.getInt(lengthOffset))
        val chunkSize = length + if (png) 12 else 8 + (length % 2)
        if (chunkSize > chunks.remaining()) return false
        chunks.position(chunks.position() + chunkSize.toInt())
      }

      return false
    }
  }

  data class StickerInput(
    val data: ByteArray,
    val contentType: String,
    val emoji: String
  )

  data class PreparedPack(
    val packKey: ByteArray,
    val encryptedManifest: ByteArray,
    val encryptedStickers: List<ByteArray>
  )

  /** Forms are opaque to the pack format layer; implementations obtain them through Signal's authenticated API. */
  interface UploadTransport<Form> {
    suspend fun getUploadForms(stickerCount: Int): UploadForms<Form>
    suspend fun upload(form: Form, encryptedData: ByteArray)
  }

  data class UploadForms<Form>(
    val packId: String,
    val manifestForm: Form,
    val stickerForms: List<Form>
  )

  data class CreatedPack(val packId: String, val packKey: ByteArray) {
    val shareUrl: String get() = "https://signal.art/addstickers/#pack_id=$packId&pack_key=${packKey.toHex()}"
  }

  /** Validate and encrypt locally, before requesting server upload forms. */
  fun prepare(title: String, author: String, stickers: List<StickerInput>): PreparedPack {
    validate(title, author, stickers)

    val packKey = ByteArray(PACK_KEY_BYTES).also(random::nextBytes)
    val keyMaterial = HKDF.deriveSecrets(packKey, "Sticker Pack".toByteArray(Charsets.UTF_8), AES_KEY_BYTES + MAC_KEY_BYTES)
    val aesKey = keyMaterial.copyOfRange(0, AES_KEY_BYTES)
    val macKey = keyMaterial.copyOfRange(AES_KEY_BYTES, AES_KEY_BYTES + MAC_KEY_BYTES)

    val manifest = Pack.Builder()
      .title(title)
      .author(author)
      .cover(Pack.Sticker.Builder().id(0).emoji(stickers.first().emoji).contentType(stickers.first().contentType).build())
      .stickers(stickers.mapIndexed { index, sticker ->
        Pack.Sticker.Builder().id(index).emoji(sticker.emoji).contentType(sticker.contentType).build()
      })
      .build()

    return PreparedPack(
      packKey = packKey,
      encryptedManifest = encrypt(Pack.ADAPTER.encode(manifest), aesKey, macKey),
      encryptedStickers = stickers.map { encrypt(it.data, aesKey, macKey) }
    )
  }

  /** Upload manifest first, then stickers; a failed CDN upload is surfaced to the caller. */
  suspend fun <Form> create(
    title: String,
    author: String,
    stickers: List<StickerInput>,
    transport: UploadTransport<Form>
  ): CreatedPack {
    val prepared = withContext(Dispatchers.Default) { prepare(title, author, stickers) }
    val forms = transport.getUploadForms(stickers.size)
    if (forms.stickerForms.size != stickers.size || forms.packId.isBlank()) {
      throw IOException("Sticker upload service returned an incomplete upload form set")
    }
    transport.upload(forms.manifestForm, prepared.encryptedManifest)
    forms.stickerForms.zip(prepared.encryptedStickers).forEach { (form, encrypted) ->
      transport.upload(form, encrypted)
    }
    return CreatedPack(forms.packId, prepared.packKey)
  }

  private fun validate(title: String, author: String, stickers: List<StickerInput>) {
    require(title.isNotBlank()) { "Sticker pack title is required" }
    require(author.isNotBlank()) { "Sticker pack author is required" }
    require(stickers.isNotEmpty()) { "A sticker pack must contain at least one sticker" }
    require(stickers.size <= MAX_STICKERS) { "A sticker pack may contain at most $MAX_STICKERS stickers" }

    stickers.forEachIndexed { index, sticker ->
      require(sticker.contentType == PNG_CONTENT_TYPE || sticker.contentType == WEBP_CONTENT_TYPE) {
        "Sticker ${index + 1} must be a PNG or WebP image"
      }
      require(sticker.data.isNotEmpty()) { "Sticker ${index + 1} is empty" }
      require(sticker.data.size <= MAX_STICKER_BYTES) {
        "Sticker ${index + 1} exceeds the $MAX_STICKER_BYTES byte limit"
      }
      require(hasMatchingSignature(sticker.data, sticker.contentType)) {
        "Sticker ${index + 1} content does not match ${sticker.contentType}"
      }
      require(!isAnimated(sticker.data, sticker.contentType)) {
        "Sticker ${index + 1} must be a still image"
      }
      require(sticker.emoji.isNotBlank()) { "Sticker ${index + 1} needs an emoji" }
    }
  }

  private fun encrypt(plaintext: ByteArray, aesKey: ByteArray, macKey: ByteArray): ByteArray {
    val iv = ByteArray(IV_BYTES).also(random::nextBytes)
    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), IvParameterSpec(iv))
    val ciphertext = cipher.doFinal(plaintext)
    val ivAndCiphertext = iv + ciphertext
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(macKey, "HmacSHA256"))
    return ivAndCiphertext + mac.doFinal(ivAndCiphertext)
  }

}

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
