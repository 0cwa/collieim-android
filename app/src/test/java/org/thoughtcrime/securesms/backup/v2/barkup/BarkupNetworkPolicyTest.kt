/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.backup.v2.barkup

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.MediaType
import okhttp3.Protocol
import okio.Buffer
import okio.BufferedSource
import org.thoughtcrime.securesms.net.Networking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Before
import org.junit.After
import java.io.IOException
import java.net.InetSocketAddress
import java.net.InetAddress
import java.net.Socket
import java.net.ServerSocket
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory
import kotlin.concurrent.thread

class BarkupNetworkPolicyTest {
  private var originalEnabled = false

  @Before
  fun enableNetwork() {
    originalEnabled = Networking.isEnabled
    Networking.isEnabled = true
  }

  @After
  fun restoreNetwork() {
    Networking.isEnabled = originalEnabled
  }

  @Test
  fun `pairing rejects buffered response after policy transition`() {
    val transitioned = AtomicBoolean(false)
    val bodyText = """{"version":1,"device_id":"abcdefghijkl","label":"device","token":"test"}"""
    val http = OkHttpClient.Builder().addInterceptor { chain ->
      val buffered = Buffer().writeUtf8(bodyText)
      val body = object : ResponseBody() {
        override fun contentType(): MediaType? = null
        override fun contentLength(): Long = buffered.size
        override fun source(): BufferedSource {
          if (transitioned.compareAndSet(false, true)) BarkupNetworkPolicy.transition(Runnable {})
          return buffered
        }
      }
      Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
    }.build()
    val offer = BarkupOffer.parse("""{"collie_barkup_pairing":1,"url":"https://example.invalid","token":"test","expires_at":"2099-01-01T00:00:00Z"}""")
    val client = BarkupClient(offer.api, http = http)
    val failure = assertThrows(IOException::class.java) { client.redeem(offer) }
    assertTrue(transitioned.get())
    assertEquals("Barkup network policy changed", failure.message)
  }

  @Test
  fun `socket factory rejects disabled stale canceled and invalid proxy policies`() {
    val owner = BarkupNetworkPolicy.SocketOwner(BarkupNetworkPolicy.currentGeneration())
    val factory = BarkupSocketFactory(owner) { Proxy.NO_PROXY }
    Networking.isEnabled = false
    assertThrows(IOException::class.java) { factory.createSocket() }
    Networking.isEnabled = true
    assertThrows(IOException::class.java) { BarkupSocketFactory(owner) { Networking.DUMMY_PROXY }.createSocket() }
    assertThrows(UnsupportedOperationException::class.java) { factory.createSocket("example.invalid", 443) }
    owner.cancel()
    assertThrows(IOException::class.java) { factory.createSocket() }
    val stale = BarkupSocketFactory(BarkupNetworkPolicy.SocketOwner(BarkupNetworkPolicy.currentGeneration())) { Proxy.NO_PROXY }
    BarkupNetworkPolicy.transition(Runnable {})
    assertThrows(IOException::class.java) { stale.createSocket() }
  }

  @Test
  fun `stale socket does not connect to server`() {
    val server = ServerSocket(0).apply { soTimeout = 500 }
    try {
      val owner = BarkupNetworkPolicy.SocketOwner(BarkupNetworkPolicy.currentGeneration())
      val socket = BarkupSocketFactory(owner) { Proxy.NO_PROXY }.createSocket()
      BarkupNetworkPolicy.transition(Runnable {})
      assertThrows(IOException::class.java) { socket.connect(InetSocketAddress("127.0.0.1", server.localPort)) }
      assertThrows(java.net.SocketTimeoutException::class.java) { server.accept() }
    } finally {
      server.close()
    }
  }

  @Test
  fun `canceling pairing cancels its running call`() = runBlocking {
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val canceled = CountDownLatch(1)
    val call = AtomicReference<okhttp3.Call>()
    val http = OkHttpClient.Builder().eventListener(object : okhttp3.EventListener() {
      override fun canceled(call: okhttp3.Call) { canceled.countDown() }
    }).addInterceptor { chain ->
      call.set(chain.call())
      entered.countDown()
      release.await(10, TimeUnit.SECONDS)
      throw IOException("test completed")
    }.build()
    val offer = BarkupOffer.parse("""{"collie_barkup_pairing":1,"url":"https://example.invalid","token":"test","expires_at":"2099-01-01T00:00:00Z"}""")
    val client = BarkupClient(offer.api, http = http)
    val job = launch(Dispatchers.Default) { client.redeemCancellable(offer) }
    try {
      assertTrue(entered.await(10, TimeUnit.SECONDS))
      job.cancel()
      assertTrue(canceled.await(10, TimeUnit.SECONDS))
      assertTrue(call.get().isCanceled())
    } finally {
      release.countDown()
      job.join()
    }
  }

  @Test
  fun `registration waits for a policy transition to publish`() {
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val registered = CountDownLatch(1)
    val starting = CountDownLatch(1)
    val transition = thread {
      BarkupNetworkPolicy.transition(Runnable {
        entered.countDown()
        release.await(10, TimeUnit.SECONDS)
      })
    }
    var registering: Thread? = null
    try {
      assertTrue(entered.await(10, TimeUnit.SECONDS))
      registering = thread {
        starting.countDown()
        BarkupNetworkPolicy.register(OkHttpClient())
        registered.countDown()
      }
      assertTrue(starting.await(10, TimeUnit.SECONDS))
      assertTrue(!registered.await(200, TimeUnit.MILLISECONDS))
      release.countDown()
      assertTrue(registered.await(10, TimeUnit.SECONDS))
    } finally {
      release.countDown()
      transition.join(10000)
      registering?.join(10000)
    }
  }

  @Test
  fun `canceling a client invalidates its dedicated DNS resolver`() {
    val oldEnabled = Networking.isEnabled
    val oldProxy = Networking.socksProxy
    try {
      Networking.isEnabled = true
      Networking.socksProxy = null
      val dns = BarkupDns.create()
      val http = OkHttpClient.Builder().dns(dns).build()
      val client = BarkupClient(barkupApi("https://example.invalid"), http = http)
      assertTrue(dns.lookup("127.0.0.1").isNotEmpty())
      client.cancel()
      assertThrows(UnknownHostException::class.java) { dns.lookup("127.0.0.1") }
    } finally {
      Networking.isEnabled = oldEnabled
      Networking.socksProxy = oldProxy
    }
  }

  @Test
  fun `disabled network blocks a system socks route before connection`() {
    val oldEnabled = Networking.isEnabled
    val proxy = ServerSocket(0).apply { soTimeout = 500 }
    try {
      Networking.isEnabled = false
      val selector = object : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> = listOf(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", proxy.localPort)))
        override fun connectFailed(uri: URI?, address: SocketAddress?, failure: IOException?) = Unit
      }
      val client = BarkupClient.newHttpClient().newBuilder().proxySelector(selector).build()
      assertThrows(IOException::class.java) { client.newCall(Request.Builder().url("http://example.invalid/").build()).execute() }
      assertThrows(java.net.SocketTimeoutException::class.java) { proxy.accept() }
    } finally {
      Networking.isEnabled = oldEnabled
      proxy.close()
    }
  }

  @Test
  fun `cancel while enrollment check is running prevents request`() {
    val entering = CountDownLatch(1)
    val release = CountDownLatch(1)
    val finished = CountDownLatch(1)
    val dispatched = AtomicBoolean(false)
    val http = OkHttpClient.Builder().addInterceptor { chain ->
      dispatched.set(true)
      chain.proceed(chain.request())
    }.build()
    val client = BarkupClient(barkupApi("https://example.invalid"), http = http, checkActive = {
      entering.countDown()
      release.await(10, TimeUnit.SECONDS)
    })
    val worker = thread {
      try {
        client.snapshots()
      } catch (_: IOException) {
      } finally {
        finished.countDown()
      }
    }
    try {
      assertTrue(entering.await(10, TimeUnit.SECONDS))
      client.cancel()
      release.countDown()
      assertTrue(finished.await(10, TimeUnit.SECONDS))
      assertTrue(!dispatched.get())
    } finally {
      release.countDown()
      worker.join(10000)
    }
  }

  @Test
  fun `resolver captured under old policy rejects later lookups`() {
    val resolver = BarkupDns.create()
    BarkupNetworkPolicy.transition(Runnable {})
    assertThrows(UnknownHostException::class.java) { resolver.lookup("127.0.0.1") }
  }

  @Test
  fun `transition while a socket is being created prevents the request`() {
    val entering = CountDownLatch(1)
    val release = CountDownLatch(1)
    val received = CountDownLatch(1)
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/") { exchange ->
      received.countDown()
      exchange.close()
    }
    server.start()
    val sockets = object : SocketFactory() {
      override fun createSocket(): Socket {
        val socket = Socket()
        entering.countDown()
        release.await(10, TimeUnit.SECONDS)
        return socket
      }
      override fun createSocket(host: String, port: Int): Socket = throw UnsupportedOperationException()
      override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = throw UnsupportedOperationException()
      override fun createSocket(host: InetAddress, port: Int): Socket = throw UnsupportedOperationException()
      override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = throw UnsupportedOperationException()
    }
    val client = OkHttpClient.Builder().socketFactory(sockets).build()
    val generation = BarkupNetworkPolicy.register(client)
    val request = Request.Builder().url("http://127.0.0.1:${server.address.port}/").build()
    val call = BarkupNetworkPolicy.newCall(client, generation, request)
    val worker = thread {
      try {
        call.execute().close()
      } catch (_: IOException) {
      } finally {
        BarkupNetworkPolicy.finish(call)
      }
    }
    try {
      assertTrue(entering.await(10, TimeUnit.SECONDS))
      BarkupNetworkPolicy.transition(Runnable {})
      release.countDown()
      worker.join(10000)
      assertTrue(!worker.isAlive)
      assertTrue(call.isCanceled())
      assertEquals(1L, received.count)
    } finally {
      release.countDown()
      worker.join(10000)
      server.stop(0)
    }
  }

  @Test
  fun `policy transition cancels a call waiting for a response`() {
    val received = CountDownLatch(1)
    val release = CountDownLatch(1)
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/") { exchange ->
      received.countDown()
      release.await(10, TimeUnit.SECONDS)
      exchange.close()
    }
    server.start()
    val client = OkHttpClient()
    val generation = BarkupNetworkPolicy.register(client)
    val request = Request.Builder().url("http://127.0.0.1:${server.address.port}/").build()
    val call = BarkupNetworkPolicy.newCall(client, generation, request)
    val finished = CountDownLatch(1)
    val worker = thread {
      try {
        call.execute().close()
      } catch (_: IOException) {
        // Cancellation closes the socket while the server is still holding the response.
      } finally {
        BarkupNetworkPolicy.finish(call)
        finished.countDown()
      }
    }
    try {
      assertTrue(received.await(10, TimeUnit.SECONDS))
      BarkupNetworkPolicy.transition(Runnable {})
      assertTrue(call.isCanceled())
      assertTrue(finished.await(10, TimeUnit.SECONDS))
    } finally {
      release.countDown()
      worker.join(10000)
      server.stop(0)
    }
  }

  @Test
  fun `policy transition cancels calls evicts pooled connections and requires a fresh client`() {
    val ports = mutableListOf<Int>()
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/") { exchange ->
      synchronized(ports) { ports.add(exchange.remoteAddress.port) }
      exchange.sendResponseHeaders(200, 0)
      exchange.responseBody.close()
    }
    server.start()
    try {
      val request = Request.Builder().url("http://127.0.0.1:${server.address.port}/").build()
      val client = OkHttpClient()
      val generation = BarkupNetworkPolicy.register(client)
      fun execute(http: OkHttpClient, epoch: Long) {
        val call = BarkupNetworkPolicy.newCall(http, epoch, request)
        try {
          call.execute().use { assertEquals(200, it.code) }
        } finally {
          BarkupNetworkPolicy.finish(call)
        }
      }
      execute(client, generation)
      execute(client, generation)
      assertEquals(ports[0], ports[1])
      assertEquals(1, client.connectionPool.idleConnectionCount())
      val pending = BarkupNetworkPolicy.newCall(client, generation, request)
      BarkupNetworkPolicy.transition(Runnable {})
      assertTrue(pending.isCanceled())
      BarkupNetworkPolicy.finish(pending)
      assertEquals(0, client.connectionPool.connectionCount())
      assertThrows(IOException::class.java) { BarkupNetworkPolicy.newCall(client, generation, request) }
      val fresh = OkHttpClient()
      execute(fresh, BarkupNetworkPolicy.register(fresh))
      assertNotEquals(ports[1], ports[2])
    } finally {
      server.stop(0)
    }
  }
}
