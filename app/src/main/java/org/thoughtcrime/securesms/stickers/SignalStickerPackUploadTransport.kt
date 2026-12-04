package org.thoughtcrime.securesms.stickers

import org.signal.libsignal.net.AuthStickersService
import org.signal.libsignal.net.RequestResult
import org.signal.libsignal.net.S3UploadForm
import org.signal.network.api.CdnApi
import org.whispersystems.signalservice.api.websocket.SignalWebSocket
import java.io.IOException

/** Sticker-pack upload transport: authenticated form requests go through the chat connection, while bytes go to CDN0. */
class SignalStickerPackUploadTransport(
  private val authWebSocket: SignalWebSocket.AuthenticatedWebSocket,
  private val cdnApi: CdnApi
) : StickerPackCreator.UploadTransport<S3UploadForm> {

  override suspend fun getUploadForms(stickerCount: Int): StickerPackCreator.UploadForms<S3UploadForm> {
    val result = authWebSocket.runCatchingWithChatConnection { connection ->
      AuthStickersService(connection).getStickerUploadForms(stickerCount)
    }
    val forms = result.getOrThrow("Could not get sticker upload forms")
    return StickerPackCreator.UploadForms(
      packId = forms.packId,
      manifestForm = forms.manifestUploadForm,
      stickerForms = forms.stickerUploadForms
    )
  }

  override suspend fun upload(form: S3UploadForm, encryptedData: ByteArray) {
    cdnApi.uploadSticker(form, encryptedData).getOrThrow("Could not upload sticker pack data")
  }

  private fun <T> RequestResult<T, *>.getOrThrow(operation: String): T = when (this) {
    is RequestResult.Success -> result
    is RequestResult.NonSuccess -> throw IOException("$operation: $error")
    is RequestResult.RetryableNetworkError -> throw networkError
    is RequestResult.ApplicationError -> throw cause
  }
}
