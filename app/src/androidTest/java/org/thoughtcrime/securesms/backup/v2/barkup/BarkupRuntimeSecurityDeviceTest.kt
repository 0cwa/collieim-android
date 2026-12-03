/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.backup.v2.barkup

import android.system.ErrnoException
import android.system.OsConstants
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
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.Socket
import java.security.KeyStore
import java.util.Collections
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
    BarkupNetworkPolicy.transition { Networking.isEnabled = true; Networking.socksProxy = null }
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
    try {
      SignalStore.collieBarkup.disable()
      CollieRemoteArchiveJob.disconnect()
    } finally {
      BarkupNetworkPolicy.transition { Networking.socksProxy = oldProxy; Networking.isEnabled = oldEnabled }
    }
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

  private abstract class LoopbackFixture : Closeable {
    protected val lock = Any()
    private var closing = false
    private val sockets = mutableListOf<Socket>()
    private val workers = mutableListOf<Thread>()
    private val failure = AtomicReference<Throwable>()
    private val barriers = mutableMapOf<Int, CountDownLatch>()

    protected fun register(socket: Socket): Boolean = synchronized(lock) {
      if (closing) { socket.close(); false } else { sockets.add(socket); true }
    }

    // Never discard worker failures based on later socket state: teardown may race a real error.
    private fun record(t: Throwable) { failure.compareAndSet(null, t) }

    protected fun start(block: () -> Unit): Boolean = synchronized(lock) {
      if (closing) return@synchronized false
      val worker = thread(start = false) { try { block() } catch (t: Throwable) { record(t) } }
      workers.add(worker)
      worker.start()
      true
    }

    // A marker accepted after completed client calls drains earlier loopback connections from the accept queue.
    fun awaitAcceptor(port: Int) {
      Socket().use { marker ->
        marker.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        val ack = CountDownLatch(1)
        synchronized(lock) { check(!closing); barriers[marker.localPort] = ack }
        try {
          marker.connect(InetSocketAddress("127.0.0.1", port), 5000)
          assertTrue("acceptor barrier timed out", ack.await(5, TimeUnit.SECONDS))
        } finally { synchronized(lock) { barriers.remove(marker.localPort) } }
      }
    }

    protected fun acknowledgeBarrier(socket: Socket): Boolean {
      val ack = synchronized(lock) { barriers.remove(socket.port) } ?: return false
      socket.close()
      ack.countDown()
      return true
    }

    protected fun acceptor(listener: ServerSocket, handler: (Socket) -> Unit): Thread = thread {
      try {
        listener.soTimeout = 250
        while (true) {
          val socket = try {
            listener.accept()
          } catch (_: SocketTimeoutException) {
            if (synchronized(lock) { closing }) break else continue
          }
          handler(socket)
        }
      } catch (t: Throwable) { record(t) }
    }

    protected fun shutdown(listener: ServerSocket, acceptor: Thread) {
      val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
      val cleanupFailures = mutableListOf<Throwable>()
      synchronized(lock) {
        closing = true
        sockets.forEach { socket ->
          runCatching { socket.close() }.onFailure { cleanupFailures.add(it) }
        }
      }
      // Workers cannot be added once closing is set; attempt every join even after a timeout.
      val pending = synchronized(lock) { listOf(acceptor) + workers.toList() }
      var interrupted: InterruptedException? = null
      pending.forEach { worker ->
        val remaining = deadline - System.nanoTime()
        if (remaining > 0) {
          try { TimeUnit.NANOSECONDS.timedJoin(worker, remaining) } catch (e: InterruptedException) { interrupted = e }
        }
      }
      runCatching { listener.close() }.onFailure { cleanupFailures.add(it) }
      if (interrupted != null) Thread.currentThread().interrupt()
      val alive = pending.count { it.isAlive }
      interrupted?.let { cleanupFailures.add(it) }
      if (alive != 0) cleanupFailures.add(AssertionError("$alive loopback threads did not stop"))

      val primary = failure.get() ?: cleanupFailures.firstOrNull() ?: return
      cleanupFailures.filter { it !== primary }.forEach(primary::addSuppressed)
      throw AssertionError("loopback fixture failed", primary)
    }
  }

  private class Connection(val peerPort: Int) {
    val requests = AtomicInteger()
    val closed = CountDownLatch(1)
  }

  private inner class KeepAliveServer : LoopbackFixture() {
    private val listener = serverContext.serverSocketFactory.createServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
    val connections = Collections.synchronizedList(mutableListOf<Connection>())
    val port get() = listener.localPort
    val url get() = "https://127.0.0.1:$port"
    private val acceptor = acceptor(listener) { socket ->
      if (!acknowledgeBarrier(socket) && register(socket)) {
        val connection = Connection(socket.port)
        connections.add(connection)
        start {
          try {
            socket.use {
              val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
              while (input.readLine() != null) {
                while (true) { if (input.readLine().isNullOrEmpty()) break }
                connection.requests.incrementAndGet()
                socket.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n[]".toByteArray()); flush() }
              }
            }
          } finally {
            connection.closed.countDown()
          }
        }
      }
    }
    override fun close() = shutdown(listener, acceptor)
  }

  private class LoopbackSocks(private val destinationPort: Int) : LoopbackFixture() {
    private val listener = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
    val attempts = AtomicInteger()
    val tunnels = AtomicInteger()
    val completed = CountDownLatch(1)
    val upstreamPorts = Collections.synchronizedList(mutableListOf<Int>())
    val port get() = listener.localPort
    private val acceptor = acceptor(listener) { client ->
      if (!acknowledgeBarrier(client)) {
        attempts.incrementAndGet()
        if (register(client)) start worker@ {
          val reverseFinished = CountDownLatch(1)
          try {
            client.use {
              client.soTimeout = 10000
              val input = java.io.DataInputStream(client.getInputStream())
              val output = client.getOutputStream()
              if (input.readUnsignedByte() != 5) throw IOException("Invalid SOCKS version")
              val methods = ByteArray(input.readUnsignedByte()); input.readFully(methods)
              if (!methods.contains(0.toByte())) throw IOException("No no-auth method")
              output.write(byteArrayOf(5, 0)); output.flush()
              if (input.readUnsignedByte() != 5 || input.readUnsignedByte() != 1 || input.readUnsignedByte() != 0) throw IOException("Invalid SOCKS request")
              val address = when (input.readUnsignedByte()) {
                1 -> ByteArray(4).also { input.readFully(it) }.joinToString(".") { (it.toInt() and 255).toString() }
                3 -> ByteArray(input.readUnsignedByte()).also { input.readFully(it) }.toString(Charsets.US_ASCII)
                else -> throw IOException("Unexpected address type")
              }
              val port = input.readUnsignedShort()
              if (address != "127.0.0.1" || port != destinationPort) throw IOException("Unexpected destination")
              val target = Socket()
              if (!register(target)) return@worker
              target.use {
                target.connect(InetSocketAddress("127.0.0.1", destinationPort), 5000)
                upstreamPorts.add(target.localPort)
                output.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0)); output.flush()
                tunnels.incrementAndGet()
                client.soTimeout = 0
                if (!start {
                    try {
                      target.getInputStream().copyTo(output)
                      try {
                        client.shutdownOutput()
                      } catch (e: IOException) {
                        // Eviction can disconnect the client before the relay forwards upstream EOF.
                        if ((e.cause as? ErrnoException)?.errno != OsConstants.ENOTCONN) throw e
                      }
                    } finally {
                      reverseFinished.countDown()
                    }
                  }) return@worker
                input.copyTo(target.getOutputStream())
                target.shutdownOutput()
                if (!reverseFinished.await(5, TimeUnit.SECONDS)) throw IOException("SOCKS relay did not finish")
              }
            }
          } finally {
            completed.countDown()
          }
        }
      }
    }
    override fun close() = shutdown(listener, acceptor)
  }

  @Test fun fixturePreservesTlsFailureDuringShutdown() {
    val entered = CountDownLatch(1)
    val closed = CountDownLatch(1)
    val release = CountDownLatch(1)
    val expected = javax.net.ssl.SSLHandshakeException("fixture failure before close")
    val workerCloseFailure = IOException("worker socket close failure")
    val shutdownCloseFailure = IOException("shutdown socket close failure")
    val fixture = object : LoopbackFixture() {
      private val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
      private val acceptor = acceptor(listener) { it.close() }
      init {
        register(object : Socket() {
          override fun close() {
            super.close()
            closed.countDown()
            throw shutdownCloseFailure
          }
        })
        start {
          val workerSocket = object : Socket() {
            override fun close() {
              super.close()
              throw workerCloseFailure
            }
          }
          workerSocket.use {
            try {
              throw expected
            } finally {
              entered.countDown()
              if (!release.await(5, TimeUnit.SECONDS)) throw AssertionError("failure release timed out")
            }
          }
        }
      }
      override fun close() = shutdown(listener, acceptor)
    }
    val failureStarted = entered.await(5, TimeUnit.SECONDS)
    val reported = AtomicReference<Throwable>()
    val closer = thread { try { fixture.close() } catch (t: Throwable) { reported.set(t) } }
    try {
      assertTrue("worker did not reach its failure", failureStarted)
      assertTrue(closed.await(5, TimeUnit.SECONDS))
    } finally { release.countDown(); closer.join(5000) }
    assertTrue("fixture close did not finish", !closer.isAlive)
    assertTrue("original TLS failure was lost", reported.get()?.cause === expected)
    assertTrue("close failures were not suppressed", expected.suppressed.contentEquals(arrayOf(workerCloseFailure, shutdownCloseFailure)))
  }

  @Test fun proxyCutoversEvictPooledTlsConnections() {
    KeepAliveServer().use { server ->
      LoopbackSocks(server.port).use { proxyA ->
        LoopbackSocks(server.port).use { proxyB ->
          fun client(): Pair<BarkupClient, OkHttpClient> {
            val http = BarkupClient.newHttpClient().newBuilder().sslSocketFactory(clientContext.socketFactory, trust)
              .callTimeout(10, TimeUnit.SECONDS).build()
            return BarkupClient(barkupApi(server.url), http = http) to http
          }
          fun switchTo(proxy: LoopbackSocks) {
            BarkupNetworkPolicy.transition { Networking.socksProxy = org.thoughtcrime.securesms.net.SocksProxy("127.0.0.1", proxy.port) }
          }
          val (direct, directHttp) = client()
          repeat(2) { assertTrue(direct.snapshots().isEmpty()) }
          server.awaitAcceptor(server.port)
          assertEquals(1, server.connections.size)
          val directConnection = server.connections[0]
          assertEquals(2, directConnection.requests.get())
          assertEquals(1, directHttp.connectionPool.idleConnectionCount())
          switchTo(proxyA)
          assertEquals(0, directHttp.connectionPool.idleConnectionCount())
          assertTrue(directConnection.closed.await(5, TimeUnit.SECONDS))
          assertThrows(IOException::class.java) { direct.snapshots() }
          server.awaitAcceptor(server.port)
          assertEquals(1, server.connections.size)
          assertEquals(2, directConnection.requests.get())
          val (a, aHttp) = client()
          repeat(2) { assertTrue(a.snapshots().isEmpty()) }
          proxyA.awaitAcceptor(proxyA.port)
          server.awaitAcceptor(server.port)
          assertEquals(1, proxyA.attempts.get()); assertEquals(1, proxyA.tunnels.get())
          assertEquals(2, server.connections.size)
          val aConnection = server.connections[1]
          assertEquals(proxyA.upstreamPorts.single(), aConnection.peerPort)
          assertEquals(2, aConnection.requests.get())
          assertEquals(1, aHttp.connectionPool.idleConnectionCount())
          switchTo(proxyB)
          assertEquals(0, aHttp.connectionPool.idleConnectionCount())
          assertTrue(aConnection.closed.await(5, TimeUnit.SECONDS))
          assertTrue(proxyA.completed.await(5, TimeUnit.SECONDS))
          assertThrows(IOException::class.java) { a.snapshots() }
          val (b, bHttp) = client()
          assertTrue(b.snapshots().isEmpty())
          server.awaitAcceptor(server.port)
          proxyA.awaitAcceptor(proxyA.port)
          proxyB.awaitAcceptor(proxyB.port)
          assertEquals(1, proxyB.attempts.get()); assertEquals(1, proxyB.tunnels.get())
          assertEquals(1, proxyA.attempts.get()); assertEquals(1, proxyA.tunnels.get())
          assertEquals(3, server.connections.size)
          assertEquals(proxyB.upstreamPorts.single(), server.connections[2].peerPort)
          assertEquals(1, server.connections[2].requests.get())
          assertEquals(2, aConnection.requests.get()); assertEquals(2, directConnection.requests.get())
          bHttp.connectionPool.evictAll()
          assertTrue(server.connections[2].closed.await(5, TimeUnit.SECONDS))
          assertTrue(proxyB.completed.await(5, TimeUnit.SECONDS))
        }
      }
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
