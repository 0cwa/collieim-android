/*
 * Copyright 2026 0cwa
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.translation

import android.content.Context
import android.os.Binder
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.collie.translation.ipc.v1.CapabilityChangeEvent
import org.collie.translation.ipc.v1.ITranslationCallback
import org.collie.translation.ipc.v1.ITranslationProvider
import org.collie.translation.ipc.v1.TranslationContract
import org.collie.translation.ipc.v1.TranslationRequest
import org.collie.translation.ipc.v1.TranslationResult
import java.util.UUID

/** One foreground session. The caller serializes submissions and supplies a fresh eligibility check. */
@MainThread
internal class InlineTranslationSession(
  context: Context,
  private val identity: CollieglotIdentity,
  private val endpoint: VerifiedTranslationService,
  private val onInvalidated: (InlineTranslationSession, Boolean) -> Unit
) {
  private val main = Handler(Looper.getMainLooper())
  private val binding = CollieglotBinding(context, endpoint, ::invalidate)
  private var provider: ITranslationProvider? = null

  @Volatile
  private var session: Session? = null

  @Volatile
  private var invalid = false

  @Volatile
  private var pending: Pending? = null

  private val callback = object : ITranslationCallback.Stub() {
    override fun onTranslationResult(result: TranslationResult?) {
      if (Binder.getCallingUid() != endpoint.uid || invalid || result == null) return
      val request = pending ?: return
      val expected = session ?: return
      if (!expected.capabilities.isReplyTo(result, expected.token, request.token)) return
      request.result.complete(expected.capabilities.output(result))
    }

    override fun onCapabilitiesChanged(event: CapabilityChangeEvent?) {
      if (Binder.getCallingUid() != endpoint.uid || invalid || event == null) return
      val expected = session ?: return
      if (expected.token != event.sessionToken) return
      if (event.capabilityEpoch > expected.capabilities.capabilityEpoch ||
        event.grantEpoch > expected.capabilities.grantEpoch
      ) {
        invalid = true
        pending?.result?.complete(null)
        val refresh = event.grantEpoch == expected.capabilities.grantEpoch &&
          event.reasonCode == TranslationContract.REASON_ROUTES_CHANGED
        main.post { onInvalidated(this@InlineTranslationSession, refresh) }
      }
    }
  }

  suspend fun open(): Boolean {
    val remote = binding.open() ?: return false
    provider = remote

    // Keep ownership of any token returned while the view is being retired.
    return withContext(NonCancellable) {
      val caps = withContext(Dispatchers.IO) {
        if (invalid || identity.service() != endpoint) null
        else binderCall { remote.getCapabilities(InlineTranslationCapabilities.VERSION) }?.let(InlineTranslationCapabilities::parse)
      } ?: return@withContext false
      val open = withContext(Dispatchers.IO) {
        if (invalid || identity.service() != endpoint) null
        else binderCall { remote.openSession(callback, InlineTranslationCapabilities.VERSION) }
      } ?: return@withContext false
      val token = open.sessionToken?.takeIf { InlineTranslationCapabilities.sessionToken.matches(it) }
      if (open.statusCode != TranslationContract.STATUS_OK ||
        open.negotiatedProtocolVersion != InlineTranslationCapabilities.VERSION ||
        !caps.matches(open.capabilityEpoch, open.grantEpoch) ||
        token == null ||
        invalid
      ) {
        if (token != null) withContext(Dispatchers.IO) { binderCall { remote.closeSession(token) } }
        return@withContext false
      }
      session = Session(token, caps)
      true
    }
  }

  fun isCurrent(): Boolean = !invalid && session != null

  suspend fun translate(
    direction: TranslationDirection,
    body: String,
    maySend: () -> Boolean,
    stillVisible: suspend () -> Boolean
  ): String? {
    val remote = provider ?: return null
    val current = session ?: return null
    if (invalid || direction !in current.capabilities.readyDirections || !current.capabilities.acceptsInput(body)) return null

    val request = Pending(UUID.randomUUID().toString())
    pending = request
    var dispatched = false
    var completed = false
    try {
      if (!revalidate(direction)) return null
      if (!stillVisible()) return null

      val ack = withContext(Dispatchers.IO) {
        if (invalid || !maySend()) return@withContext null
        // The database eligibility check may have overlapped an opt-out or a lifecycle change.
        if (invalid || !isActive) return@withContext null
        dispatched = true
        binderCall {
          remote.submitTranslation(
            TranslationRequest().apply {
              sessionToken = current.token
              requestToken = request.token
              detectionMode = TranslationContract.DETECTION_FIXED_SOURCE
              sourceTag = direction.source
              targetTag = direction.target
              text = body
            }
          )
        }
      }

      if (!dispatched) return null
      if (ack == null || !current.capabilities.matches(ack.capabilityEpoch, ack.grantEpoch)) {
        invalidate()
        return null
      }
      if (ack.statusCode != TranslationContract.STATUS_ACCEPTED) {
        if (ack.statusCode != TranslationContract.STATUS_BUSY && ack.statusCode != TranslationContract.STATUS_RATE_LIMITED) invalidate()
        return null
      }

      val result = withTimeoutOrNull(TRANSLATION_TIMEOUT_MS) { Terminal(request.result.await()) }
      completed = result != null
      if (!completed) invalidate()
      if (invalid) return null
      return result?.text
    } finally {
      pending = null
      if (dispatched && !completed) {
        withContext(NonCancellable + Dispatchers.IO) {
          binderCall { remote.cancelRequest(current.token, request.token) }
        }
      }
    }
  }

  suspend fun close() {
    retire()
    val remote = provider
    val token = session?.token
    provider = null
    session = null
    binding.close()
    if (remote != null && token != null) {
      withContext(NonCancellable + Dispatchers.IO) { binderCall { remote.closeSession(token) } }
    }
  }

  fun retire() {
    invalid = true
    pending?.result?.complete(null)
  }

  suspend fun revalidate(direction: TranslationDirection): Boolean {
    val remote = provider ?: return false
    val current = session ?: return false
    if (invalid) return false
    val latest = withContext(Dispatchers.IO) {
      if (invalid || identity.service() != endpoint) null
      else binderCall { remote.getCapabilities(InlineTranslationCapabilities.VERSION) }?.let(InlineTranslationCapabilities::parse)
    }
    if (latest != null && latest == current.capabilities) return direction in latest.readyDirections && !invalid

    if (!invalid) {
      retire()
      val refresh = latest != null &&
        latest.grantEpoch == current.capabilities.grantEpoch &&
        latest.capabilityEpoch > current.capabilities.capabilityEpoch
      onInvalidated(this, refresh)
    }
    return false
  }

  private fun invalidate() {
    if (invalid) return
    retire()
    onInvalidated(this, false)
  }

  private data class Session(val token: String, val capabilities: InlineTranslationCapabilities)
  private data class Pending(val token: String, val result: CompletableDeferred<String?> = CompletableDeferred())
  private data class Terminal(val text: String?)

  companion object {
    private const val TRANSLATION_TIMEOUT_MS = 15_000L
  }
}
