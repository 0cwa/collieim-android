/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.backup.v2.barkup

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.thoughtcrime.securesms.net.Networking
import java.io.IOException
import java.net.Proxy
import java.net.Socket
import java.util.WeakHashMap

/** Serializes policy transitions with the registration of every Barkup call. */
object BarkupNetworkPolicy {
  private val lock = Any()
  private var generation = 0L
  private val clients = WeakHashMap<OkHttpClient, Boolean>()
  private val calls = mutableSetOf<Call>()
  private val connectingSockets = mutableMapOf<Socket, SocketOwner>()

  internal class SocketOwner(val generation: Long) {
    internal var canceled = false
    fun cancel() = synchronized(lock) {
      canceled = true
      connectingSockets.filterValues { it === this }.keys.toList().forEach { runCatching { it.close() } }
    }
  }

  internal fun socketProxy(owner: SocketOwner, provider: () -> Proxy): Proxy = synchronized(lock) {
    checkSocket(owner)
    provider().also { if (it == Networking.DUMMY_PROXY) throw IOException("Proxy socket address not available yet") }
  }

  internal fun beginConnect(socket: Socket, owner: SocketOwner) = synchronized(lock) {
    checkSocket(owner)
    connectingSockets[socket] = owner
  }

  internal fun finishConnect(socket: Socket, owner: SocketOwner) = synchronized(lock) {
    connectingSockets.remove(socket)
    checkSocket(owner)
  }

  internal fun forgetSocket(socket: Socket) = synchronized(lock) { connectingSockets.remove(socket); Unit }

  private fun checkSocket(owner: SocketOwner) {
    if (owner.canceled || generation != owner.generation) throw IOException("Barkup network policy changed or canceled")
    if (!Networking.isEnabled) throw IOException("Network is disabled")
  }

  @JvmStatic
  fun transition(change: Runnable) = synchronized(lock) {
    generation++
    connectingSockets.keys.toList().forEach { runCatching { it.close() } }
    calls.toList().forEach { it.cancel() }
    clients.keys.toList().forEach {
      it.dispatcher.cancelAll()
      it.connectionPool.evictAll()
    }
    change.run()
  }

  internal fun register(client: OkHttpClient): Long = synchronized(lock) {
    clients[client] = true
    generation
  }

  internal fun currentGeneration(): Long = synchronized(lock) { generation }

  internal fun checkGeneration(expectedGeneration: Long) = synchronized(lock) {
    if (generation != expectedGeneration) throw IOException("Barkup network policy changed")
  }

  internal fun newCall(client: OkHttpClient, expectedGeneration: Long, request: Request): Call = synchronized(lock) {
    if (generation != expectedGeneration) throw IOException("Barkup network policy changed")
    if (!Networking.isEnabled) throw IOException("Network is disabled")
    client.newCall(request).also { calls.add(it) }
  }

  internal fun complete(call: Call, expectedGeneration: Long) = synchronized(lock) {
    calls.remove(call)
    if (generation != expectedGeneration) throw IOException("Barkup network policy changed")
    if (!Networking.isEnabled) throw IOException("Network is disabled")
  }

  internal fun finish(call: Call) = synchronized(lock) {
    calls.remove(call)
    Unit
  }
}
