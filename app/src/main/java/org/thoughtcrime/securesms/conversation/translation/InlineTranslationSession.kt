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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.collie.translation.ipc.v1.CapabilityChangeEvent
import org.collie.translation.ipc.v1.ITranslationCallback
import org.collie.translation.ipc.v1.ITranslationProvider
import org.collie.translation.ipc.v1.TranslationContract
import org.collie.translation.ipc.v1.TranslationRequest
import org.collie.translation.ipc.v1.TranslationResult
import java.io.Closeable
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

    val caps = getCapabilities(remote) ?: return false
    UnclaimedSessionToken { closeRemoteSession(remote, it) }.use { unclaimed ->
      val open = TranslationRpc.call { active ->
        if (invalid || identity.service() != endpoint || !active()) {
          null
        } else {
          remote.openSession(callback, InlineTranslationCapabilities.VERSION)?.also { reply ->
            reply.sessionToken?.takeIf(InlineTranslationCapabilities.sessionToken::matches)?.let(unclaimed::offer)
          }
        }
      } ?: return false
      val token = open.sessionToken ?: return false
      if (open.statusCode != TranslationContract.STATUS_OK ||
        open.negotiatedProtocolVersion != InlineTranslationCapabilities.VERSION ||
        !caps.matches(open.capabilityEpoch, open.grantEpoch) ||
        invalid ||
        !unclaimed.claim(token)
      ) return false

      session = Session(token, caps)
      return true
    }
  }

  fun isCurrent(): Boolean = !invalid && session != null

  suspend fun translate(
    direction: TranslationDirection,
    body: String,
    isCurrentMessage: () -> Boolean,
    maySend: () -> Boolean,
    stillVisible: () -> Boolean
  ): String? {
    val remote = provider ?: return null
    val current = session ?: return null
    if (invalid || direction !in current.capabilities.readyDirections || !current.capabilities.acceptsInput(body)) return null

    val request = Pending(UUID.randomUUID().toString())
    pending = request
    var completed = false
    try {
      if (!revalidate(direction)) return null
      if (!withContext(Dispatchers.IO) { maySend() && isCurrentMessage() }) return null
      if (!stillVisible()) return null

      val ack = TranslationRpc.call { active ->
        if (invalid || !maySend() || !active()) return@call null
        request.dispatched = true
        // Retirement may race the transition out of the local request queue.
        if (invalid || !maySend() || !active()) return@call null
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

      if (!maySend() && !request.dispatched) return null
      if (ack == null || !current.capabilities.matches(ack.capabilityEpoch, ack.grantEpoch)) {
        invalidate()
        return null
      }
      if (ack.statusCode != TranslationContract.STATUS_ACCEPTED) {
        request.dispatched = false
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
      if (request.dispatched && !completed) {
        TranslationRpc.finish { remote.cancelRequest(current.token, request.token) }
      }
    }
  }

  fun close() {
    retire()
    val remote = provider
    val token = session?.token
    provider = null
    session = null
    binding.close()
    if (remote != null && token != null) closeRemoteSession(remote, token)
  }

  fun retire() {
    invalid = true
    pending?.result?.complete(null)
  }

  suspend fun revalidate(direction: TranslationDirection): Boolean {
    val remote = provider ?: return false
    val current = session ?: return false
    if (invalid) return false
    val latest = getCapabilities(remote)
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

  private suspend fun getCapabilities(remote: ITranslationProvider): InlineTranslationCapabilities? =
    TranslationRpc.call { active ->
      if (invalid || identity.service() != endpoint || !active()) null
      else remote.getCapabilities(InlineTranslationCapabilities.VERSION)?.let(InlineTranslationCapabilities::parse)
    }

  private fun closeRemoteSession(remote: ITranslationProvider, token: String) {
    if (InlineTranslationCapabilities.sessionToken.matches(token)) {
      TranslationRpc.finish { remote.closeSession(token) }
    }
  }

  private fun invalidate() {
    if (invalid) return
    retire()
    onInvalidated(this, false)
  }

  private data class Session(val token: String, val capabilities: InlineTranslationCapabilities)
  private class Pending(val token: String) {
    val result = CompletableDeferred<String?>()

    @Volatile
    var dispatched = false
  }
  private data class Terminal(val text: String?)

  companion object {
    private const val TRANSLATION_TIMEOUT_MS = 15_000L
  }
}

/** Holds a remote token until it is claimed outside the timed call that opened the session. */
internal class UnclaimedSessionToken(private val closeToken: (String) -> Unit) : Closeable {
  private val lock = Any()
  private var finished = false
  private var token: String? = null

  fun offer(value: String) {
    val accepted = synchronized(lock) {
      if (finished || token != null) {
        false
      } else {
        token = value
        true
      }
    }
    if (!accepted) closeToken(value)
  }

  fun claim(value: String): Boolean = synchronized(lock) {
    if (finished || token != value) {
      false
    } else {
      finished = true
      token = null
      true
    }
  }

  override fun close() {
    val unclaimed = synchronized(lock) {
      finished = true
      val previous = token
      token = null
      previous
    }
    unclaimed?.let(closeToken)
  }
}
