/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.backup.v2.barkup

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.thoughtcrime.securesms.BuildConfig
import org.thoughtcrime.securesms.jobs.CollieRemoteArchiveJob
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.net.Networking
import org.thoughtcrime.securesms.testing.SignalActivityRule
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.Socket
import java.security.KeyStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

class BarkupRuntimeSecurityDeviceTest {
  @get:Rule val harness = SignalActivityRule(othersCount = 0, networkEnabled = false)
  private var oldEnabled = false
  private var oldProxy: org.thoughtcrime.securesms.net.SocksProxy? = null
  private lateinit var serverContext: SSLContext
  private lateinit var clientContext: SSLContext
  private lateinit var trust: X509TrustManager

  @Before fun setUp() {
    oldEnabled = Networking.isEnabled
    oldProxy = Networking.socksProxy
    Networking.isEnabled = true
    Networking.socksProxy = null
    val password = "test-loopback".toCharArray()
    val store = KeyStore.getInstance("PKCS12")
    InstrumentationRegistry.getInstrumentation().context.assets.open("barkup-loopback-test.p12").use { store.load(it, password) }
    val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, password) }
    val trusted = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
      load(null)
      setCertificateEntry("loopback", store.getCertificate(store.aliases().nextElement()))
    }
    val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trusted) }
    trust = managers.trustManagers.filterIsInstance<X509TrustManager>().single()
    serverContext = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
    clientContext = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
  }

  @After fun tearDown() {
    SignalStore.collieBarkup.disable()
    CollieRemoteArchiveJob.disconnect()
    Networking.socksProxy = oldProxy
    Networking.isEnabled = oldEnabled
  }

  private fun http(): OkHttpClient {
    val owner = BarkupNetworkPolicy.SocketOwner(BarkupNetworkPolicy.currentGeneration())
    return OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
      .socketFactory(BarkupSocketFactory(owner) { Proxy.NO_PROXY })
      .sslSocketFactory(clientContext.socketFactory, trust)
      .readTimeout(30, TimeUnit.SECONDS)
      .retryOnConnectionFailure(false).build()
  }

  private inner class Server(private val response: String?, private val hold: Boolean = false) : Closeable {
    val socket = (serverContext.serverSocketFactory.createServerSocket(0, 1, InetAddress.getByName("127.0.0.1")) as SSLServerSocket)
    val received = CountDownLatch(1)
    val release = CountDownLatch(1)
    private val lock = Any()
    private var closed = false
    private var peer: Socket? = null
    val worker = thread {
      try {
        socket.accept().use { peerSocket ->
          synchronized(lock) {
            if (closed) {
              peerSocket.close()
              return@thread
            }
            peer = peerSocket
          }
          val input = peerSocket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
          input.readLine() ?: return@thread
          var contentLength = 0
          while (true) {
            val header = input.readLine() ?: return@thread
            if (header.isEmpty()) break
            if (header.substringBefore(':').equals("Content-Length", ignoreCase = true)) {
              contentLength = header.substringAfter(':').trim().toInt()
            }
          }
          repeat(contentLength) { if (input.read() == -1) return@thread }
          received.countDown()
          if (hold) release.await(30, TimeUnit.SECONDS)
          if (response != null) {
            val bytes = response.toByteArray()
            peerSocket.getOutputStream().apply {
              write("HTTP/1.1 200 OK\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
              write(bytes)
              flush()
            }
          }
        }
      } catch (_: IOException) { }
    }
    val url get() = "https://127.0.0.1:${socket.localPort}"
    override fun close() {
      val accepted = synchronized(lock) {
        closed = true
        peer.also { peer = null }
      }
      release.countDown()
      runCatching { socket.close() }
      runCatching { accepted?.close() }
      worker.join(5000)
      assertTrue("Server worker did not stop", !worker.isAlive)
    }
  }

  @Test fun conscryptHandshakeAndStaleSocket() {
    val provider = clientContext.provider.name
    assertTrue("Unexpected TLS provider: $provider", provider == "AndroidOpenSSL" || provider.contains("Conscrypt", ignoreCase = true))
    Server("ok").use { server ->
      http().newCall(Request.Builder().url(server.url).build()).execute().use { assertEquals(200, it.code); assertEquals("ok", it.body!!.string()) }
    }
    val server = (serverContext.serverSocketFactory.createServerSocket(0, 1, InetAddress.getByName("127.0.0.1")) as SSLServerSocket).apply { soTimeout = 500 }
    server.use {
      val owner = BarkupNetworkPolicy.SocketOwner(BarkupNetworkPolicy.currentGeneration())
      BarkupSocketFactory(owner) { Proxy.NO_PROXY }.createSocket().use { socket ->
        BarkupNetworkPolicy.transition(Runnable {})
        assertThrows(IOException::class.java) { socket.connect(InetSocketAddress("127.0.0.1", server.localPort)) }
        assertThrows(SocketTimeoutException::class.java) { server.accept().use {} }
      }
    }
  }

  @Test fun transitionAndCancelAbortCallsAndDisconnectClearsEnrollment() {
    for (transition in listOf(true, false)) {
      Server(null, hold = true).use { server ->
        val failed = CountDownLatch(1)
        val connectStarts = AtomicInteger()
        val client = BarkupClient(barkupApi(server.url), http = http().newBuilder().eventListener(callEvents(failed, connectStarts)).build())
        val failure = AtomicReference<Throwable>()
        val finished = CountDownLatch(1)
        val worker = thread { try { client.snapshots() } catch (t: Throwable) { failure.set(t) } finally { finished.countDown() } }
        try {
          assertTrue(server.received.await(10, TimeUnit.SECONDS))
          assertEquals(1L, failed.count)
          assertEquals(1L, finished.count)
          if (transition) BarkupNetworkPolicy.transition(Runnable {}) else client.cancel()
          assertTrue(failed.await(5, TimeUnit.SECONDS))
          assertTrue(finished.await(5, TimeUnit.SECONDS))
          assertTrue(failure.get() is IOException)
          assertEquals(1, connectStarts.get())
          assertThrows(IOException::class.java) { client.snapshots() }
          assertEquals(1, connectStarts.get())
        } finally { server.release.countDown(); worker.join(5000) }
      }
    }
    if (BuildConfig.TRAILBLAZER_BETA) {
      val account = checkNotNull(CollieRemoteArchiveJob.account())
      val attempt = SignalStore.collieBarkup.beginPairing(account)
      assertTrue(SignalStore.collieBarkup.enable(attempt, barkupApi("https://example.invalid"), BarkupCredentials("0123456789Ab", "test")) { account })
      CollieRemoteArchiveJob.disconnect()
      assertNull(SignalStore.collieBarkup.enrollment(account))
    }
  }

  private fun offer(url: String) = BarkupOffer.parse("""{"collie_barkup_pairing":1,"url":"$url","token":"test","expires_at":"2099-01-01T00:00:00Z"}""")

  private fun callEvents(failed: CountDownLatch, connectStarts: AtomicInteger) = object : okhttp3.EventListener() {
    override fun callFailed(call: okhttp3.Call, ioe: IOException) { failed.countDown() }
    override fun connectStart(call: okhttp3.Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) { connectStarts.incrementAndGet() }
  }

  @Test fun cancellationAbortsRedemption() {
    runBlocking {
      Server(null, hold = true).use { server ->
        val failed = CountDownLatch(1)
        val connectStarts = AtomicInteger()
        val http = http().newBuilder().eventListener(callEvents(failed, connectStarts)).build()
        val offer = offer(server.url)
        val client = BarkupClient(offer.api, http = http)
        val job = launch(Dispatchers.IO) { client.redeemCancellable(offer) }
        try {
          assertTrue(server.received.await(10, TimeUnit.SECONDS))
          assertEquals(1L, failed.count)
          assertTrue(job.isActive)
          withTimeout(5_000) { job.cancelAndJoin() }
          assertTrue(failed.await(5, TimeUnit.SECONDS))
          assertEquals(1, connectStarts.get())
          assertThrows(IOException::class.java) { client.redeem(offer) }
          assertEquals(1, connectStarts.get())
        } finally { server.release.countDown() }
      }
    }
  }

  @Test fun bufferedRedemptionRejectedAfterTransition() {
    val account = CollieRemoteArchiveJob.account() ?: "test-account"
    val responseJson = """{"version":1,"device_id":"abcdefghijkl","label":"device","token":"test"}"""
    Server(responseJson).use { server ->
      val offer = offer(server.url)
      val credentials = runBlocking { BarkupClient(offer.api, http = http()).redeemCancellable(offer) }
      assertEquals("abcdefghijkl", credentials.deviceId)
    }
    SignalStore.collieBarkup.beginPairing(account)
    val buffered = AtomicBoolean(false)
    val transitioned = AtomicBoolean(false)
    Server(responseJson).use { server ->
      val offer = offer(server.url)
      val http = http().newBuilder().addInterceptor { chain ->
        val response = chain.proceed(chain.request())
        val bytes = response.body!!.bytes()
        buffered.set(true)
        response.newBuilder().body(object : ResponseBody() {
          val buffer = Buffer().write(bytes)
          override fun contentType(): MediaType? = null
          override fun contentLength() = bytes.size.toLong()
          override fun source(): BufferedSource {
            if (transitioned.compareAndSet(false, true)) BarkupNetworkPolicy.transition(Runnable {})
            return buffer
          }
        }).build()
      }.build()
      val client = BarkupClient(offer.api, http = http)
      val failure = assertThrows(IOException::class.java) { runBlocking { client.redeemCancellable(offer) } }
      assertTrue(buffered.get())
      assertTrue(transitioned.get())
      assertEquals("Barkup network policy changed", failure.message)
      assertNull(SignalStore.collieBarkup.enrollment(account))
    }
  }
}
