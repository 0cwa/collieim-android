/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.backup.v2.barkup

import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory

/** Guards connections made through Barkup's socket factory against policy changes. */
internal class BarkupSocketFactory(
  private val owner: BarkupNetworkPolicy.SocketOwner,
  private val proxyProvider: () -> Proxy = { org.thoughtcrime.securesms.net.Networking.proxy }
) : SocketFactory() {
  override fun createSocket(): Socket = GuardedSocket(BarkupNetworkPolicy.socketProxy(owner, proxyProvider), owner)
  override fun createSocket(host: String, port: Int): Socket = throw UnsupportedOperationException()
  override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = throw UnsupportedOperationException()
  override fun createSocket(host: InetAddress, port: Int): Socket = throw UnsupportedOperationException()
  override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = throw UnsupportedOperationException()

  private class GuardedSocket(proxy: Proxy, private val owner: BarkupNetworkPolicy.SocketOwner) : Socket(proxy) {
    override fun connect(endpoint: SocketAddress) = connect(endpoint, 0)

    override fun connect(endpoint: SocketAddress, timeout: Int) {
      try {
        BarkupNetworkPolicy.beginConnect(this, owner)
        super.connect(endpoint, timeout)
        BarkupNetworkPolicy.finishConnect(this, owner)
      } catch (failure: Throwable) {
        runCatching { close() }
        throw failure
      } finally {
        BarkupNetworkPolicy.forgetSocket(this)
      }
    }
  }
}
