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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.collie.translation.ipc.v1.ITranslationProvider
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

  suspend fun open(): ITranslationProvider? {
    bound = true
    val bindingRequested = try {
      context.bindService(Intent(SERVICE_ACTION).setComponent(endpoint.component), this, Context.BIND_AUTO_CREATE)
    } catch (_: RuntimeException) {
      false
    }
    if (!bindingRequested) {
      close()
      return null
    }

    val binder = withTimeoutOrNull(BIND_TIMEOUT_MS) { connected.await() } ?: return null
    return withContext(Dispatchers.IO) {
      binderCall {
        if (binder.interfaceDescriptor != DESCRIPTOR) null else ITranslationProvider.Stub.asInterface(binder)
      }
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
    private const val SERVICE_ACTION = "org.collie.translation.ipc.v1.action.TRANSLATE"
    private const val DESCRIPTOR = "org.collie.translation.ipc.v1.ITranslationProvider"
  }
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
