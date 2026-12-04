/*
 * Copyright 2026 0cwa
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.translation

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.annotation.MainThread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.collie.translation.ipc.v1.ITranslationCallback
import org.collie.translation.ipc.v1.ITranslationProvider
import org.collie.translation.ipc.v1.SessionOpenResult
import org.collie.translation.ipc.v1.SubmitAck
import org.collie.translation.ipc.v1.TranslationRequest
import org.collie.translation.ipc.v2.ITranslationProviderV2
import org.collie.translation.ipc.v2.TranslationRequestV2
import org.collie.translation.ipc.v2.TranslationRouteMode
import java.io.Closeable

@MainThread
internal class CollieglotBinding(
  context: Context,
  private val endpoint: VerifiedTranslationService,
  private val onLost: () -> Unit = {}
) : ServiceConnection, Closeable {
  private val context = context.applicationContext
  private val connected = CompletableDeferred<IBinder?>()
  private var bound = false

  suspend fun open(): ITranslationProvider? = connect(V1_ACTION, V1_DESCRIPTOR, ITranslationProvider.Stub::asInterface)

  suspend fun openV2(): ITranslationProviderV2? = connect(V2_ACTION, V2_DESCRIPTOR, ITranslationProviderV2.Stub::asInterface)

  suspend fun open(mode: TranslationMode): TranslationProviderConnection? = when (mode) {
    TranslationMode.DIRECT -> open()?.let(::DirectConnection)
    TranslationMode.VIA_ENGLISH -> openV2()?.let(::PivotConnection)
  }

  private suspend fun <T> connect(action: String, descriptor: String, asInterface: (IBinder) -> T?): T? {
    bound = true
    val bindingRequested = try {
      context.bindService(Intent(action).setComponent(endpoint.component), this, Context.BIND_AUTO_CREATE)
    } catch (_: RuntimeException) {
      false
    }
    if (!bindingRequested) {
      close()
      return null
    }

    val binder = withTimeoutOrNull(BIND_TIMEOUT_MS) { connected.await() } ?: return null
    return TranslationRpc.call {
      if (binder.interfaceDescriptor == descriptor) asInterface(binder) else null
    }
  }

  override fun onServiceConnected(name: ComponentName, service: IBinder) {
    connected.complete(service.takeIf { name == endpoint.component })
  }

  override fun onServiceDisconnected(name: ComponentName) = lost()
  override fun onBindingDied(name: ComponentName) = lost()
  override fun onNullBinding(name: ComponentName) = lost()

  private fun lost() {
    connected.complete(null)
    if (bound) onLost()
    close()
  }

  override fun close() {
    if (!bound) return
    bound = false
    connected.complete(null)
    binderCall { context.unbindService(this) }
  }

  companion object {
    private const val BIND_TIMEOUT_MS = 3_000L
    private const val V1_ACTION = "org.collie.translation.ipc.v1.action.TRANSLATE"
    private const val V1_DESCRIPTOR = "org.collie.translation.ipc.v1.ITranslationProvider"
    private const val V2_ACTION = "org.collie.translation.ipc.v2.action.TRANSLATE"
    private const val V2_DESCRIPTOR = "org.collie.translation.ipc.v2.ITranslationProviderV2"
  }
}

/** An opened session uses the same endpoint for capability checks, inference and cleanup. */
internal interface TranslationProviderConnection {
  val version: Int
  fun capabilities(): InlineTranslationCapabilities?
  fun openSession(callback: ITranslationCallback): SessionOpenResult?
  fun submitTranslation(request: TranslationRequest): SubmitAck?
  fun cancelRequest(sessionToken: String, requestToken: String)
  fun closeSession(sessionToken: String)
}

private class DirectConnection(private val remote: ITranslationProvider) : TranslationProviderConnection {
  override val version = InlineTranslationCapabilities.VERSION
  override fun capabilities() = remote.getCapabilities(version)?.let(InlineTranslationCapabilities::parse)
  override fun openSession(callback: ITranslationCallback) = remote.openSession(callback, version)
  override fun submitTranslation(request: TranslationRequest) = remote.submitTranslation(request)
  override fun cancelRequest(sessionToken: String, requestToken: String) {
    remote.cancelRequest(sessionToken, requestToken)
  }
  override fun closeSession(sessionToken: String) = remote.closeSession(sessionToken)
}

internal class PivotConnection(private val remote: ITranslationProviderV2) : TranslationProviderConnection {
  override val version = InlineTranslationCapabilities.PIVOT_VERSION
  override fun capabilities() = remote.getCapabilities(version)?.let(InlineTranslationCapabilities::parse)
  override fun openSession(callback: ITranslationCallback) = remote.openSession(callback, version)
  override fun submitTranslation(request: TranslationRequest) = remote.submitTranslation(TranslationRequestV2().apply {
    this.request = request
    routeMode = TranslationRouteMode.VIA_ENGLISH
  })
  override fun cancelRequest(sessionToken: String, requestToken: String) {
    remote.cancelRequest(sessionToken, requestToken)
  }
  override fun closeSession(sessionToken: String) = remote.closeSession(sessionToken)
}

/** Binder exceptions and malformed parcel exceptions become an unavailable provider. */
internal inline fun <T> binderCall(perform: () -> T): T? {
  return try {
    perform()
  } catch (_: android.os.RemoteException) {
    null
  } catch (_: RuntimeException) {
    null
  }
}
