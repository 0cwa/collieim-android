/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.backup.v2.barkup

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import org.signal.network.util.Tls12SocketFactory
import org.thoughtcrime.securesms.net.Networking
import org.thoughtcrime.securesms.push.SignalServiceNetworkAccess
import org.thoughtcrime.securesms.util.Environment
import org.whispersystems.signalservice.internal.util.BlacklistingTrustManager
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager

/** DoH calls have their own pool and are canceled along with Barkup transfers. */
internal class BarkupDns private constructor(val generation: Long) : Dns {
  private val canceled = AtomicBoolean(false)
  val socketOwner = BarkupNetworkPolicy.SocketOwner(generation)
  private val http: OkHttpClient
  private val resolvers: List<Dns>

  companion object {
    fun create(): BarkupDns = BarkupDns(BarkupNetworkPolicy.currentGeneration())
  }

  init {
    val trustManager = BlacklistingTrustManager.createForDefaultTrustStore()
    val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(trustManager), null) }
    http = OkHttpClient.Builder()
      .sslSocketFactory(Tls12SocketFactory(tls.socketFactory), trustManager)
      .socketFactory(BarkupSocketFactory(socketOwner))
      .proxySelector(Networking.proxySelectorForSocks)
      .followRedirects(false)
      .followSslRedirects(false)
      .retryOnConnectionFailure(false)
      .callTimeout(90, TimeUnit.SECONDS)
      .addInterceptor { chain ->
        checkActive()
        chain.proceed(chain.request())
      }
      .build()
    BarkupNetworkPolicy.register(http)
    resolvers = listOf("https://1.1.1.1/dns-query", "https://9.9.9.9/dns-query").map { url ->
      DnsOverHttps.Builder().url(url.toHttpUrl()).client(http).includeIPv6(false).build()
    }
  }

  fun cancel() {
    canceled.set(true)
    socketOwner.cancel()
    http.dispatcher.cancelAll()
    http.connectionPool.evictAll()
  }

  private fun checkActive() {
    if (canceled.get()) throw IOException("Barkup DNS canceled")
    BarkupNetworkPolicy.checkGeneration(generation)
  }

  override fun lookup(hostname: String): List<InetAddress> {
    try {
      checkActive()
      if (!Networking.isEnabled) throw IOException("Network is disabled")
      val choices = if (Networking.socksProxy == null) listOf(Dns.SYSTEM) + resolvers else resolvers
      for (resolver in choices) {
        checkActive()
        try {
          val addresses = resolver.lookup(hostname).filterNot {
            hostname in SignalServiceNetworkAccess.HOSTNAMES && !Environment.IS_DEV && (it.isAnyLocalAddress || it.isLoopbackAddress)
          }
          checkActive()
          if (addresses.isNotEmpty()) return addresses
        } catch (failure: UnknownHostException) {
          checkActive()
        }
      }
      throw UnknownHostException(hostname)
    } catch (failure: IOException) {
      throw UnknownHostException(hostname).also { it.initCause(failure) }
    }
  }
}
