/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.backup.v2.barkup

import android.os.Process
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import org.signal.archive.local.ArchivedFilesReader
import org.signal.archive.stream.EncryptedBackupReader
import org.signal.core.models.backup.MediaName
import org.signal.core.util.CryptoUtil
import org.signal.core.util.Hex
import org.thoughtcrime.securesms.BuildConfig
import org.thoughtcrime.securesms.SignalInstrumentationApplicationContext
import org.thoughtcrime.securesms.backup.v2.SelectiveBackupMedia
import org.thoughtcrime.securesms.backup.v2.local.BackupMediaSelection
import org.thoughtcrime.securesms.backup.v2.seedSelectiveBackupMessage
import org.thoughtcrime.securesms.database.JobDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobmanager.JobTracker
import org.thoughtcrime.securesms.jobmanager.impl.NetworkConstraint
import org.thoughtcrime.securesms.jobs.CollieRemoteArchiveJob
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.net.Networking
import org.thoughtcrime.securesms.testing.SignalActivityRule
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Run the two methods as separate instrumentation invocations against the same disposable app
 * data and loopback daemon. Only the first invocation seeds a synthetic account.
 */
class BarkupJobRestartDeviceTest {
  private val harness = SignalActivityRule(othersCount = 1, networkEnabled = false)
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val app get() = AppDependencies.application
  private val input get() = File(checkNotNull(instrumentation.targetContext.getExternalFilesDir(null)), "barkup-restart")
  private val checkpoint get() = File(app.noBackupFilesDir, "barkup-restart-proof")
  private val pending get() = File(app.noBackupFilesDir, "barkup-manual/pending")

  @get:Rule
  val phaseRule = TestRule { statement: Statement, description: Description ->
    object : Statement() {
      override fun evaluate() {
        assumeTrue(BuildConfig.TRAILBLAZER_BETA)
        assumeTrue(InstrumentationRegistry.getArguments().getString("holdBarkupRestartJobs") == "true")
        val phase = if (description.methodName == "stageAndInterruptManualBackup") harness.apply(statement, description) else statement
        phase.evaluate()
      }
    }
  }

  @Test
  fun stageAndInterruptManualBackup() {
    assertFalse(checkpoint.exists())
    val offer = BarkupOffer.parse(File(input, "offer.json").readText())
    assertEquals("127.0.0.1", offer.api.host)
    val fixture = listOf(
      SelectiveBackupMedia("image/jpeg", "restart-photo.jpg", byteArrayOf(21, 22, 23)),
      SelectiveBackupMedia("video/mp4", "restart-video.mp4", byteArrayOf(24, 25, 26))
    )
    seedSelectiveBackupMessage(harness.others.single(), System.currentTimeMillis() - 1, "Restart proof", fixture)

    withLoopbackClient(interruptPublish = true) { http ->
      val credentials = BarkupClient(offer.api, http = http).redeem(offer)
      val account = checkNotNull(CollieRemoteArchiveJob.account())
      val attempt = SignalStore.collieBarkup.beginPairing(account)
      assertTrue(SignalStore.collieBarkup.enable(attempt, offer.api, credentials) { account })

      val jobs = JobDatabase.getInstance(app)
      val selection = BackupMediaSelection.fromMask(0).toggle(BackupMediaSelection.Category.PHOTOS)
      val enrollmentId = checkNotNull(SignalStore.collieBarkup.enrollment(account)).id
      val barrier = CollieRemoteArchiveJob.beginKeyRotationBarrier()
      try {
        val rejected = runBlocking { CollieRemoteArchiveJob.enqueueManual(selection, enrollmentId) }
        assertEquals(CollieRemoteArchiveJob.ManualEnqueueResult.ROTATION_IN_PROGRESS, rejected)
        assertNull(jobs.getMostEligibleJobInQueue(CollieRemoteArchiveJob.MANUAL_QUEUE))
      } finally {
        CollieRemoteArchiveJob.endKeyRotationBarrier(barrier)
      }

      val admitted = runBlocking { CollieRemoteArchiveJob.enqueueManual(selection, enrollmentId) }
      assertEquals(CollieRemoteArchiveJob.ManualEnqueueResult.ENQUEUED, admitted)
      val queued = checkNotNull(jobs.getMostEligibleJobInQueue(CollieRemoteArchiveJob.MANUAL_QUEUE))
      val expected = "E$enrollmentId:${selection.mask}"
      assertEquals(expected, queued.serializedData!!.toString(Charsets.US_ASCII))
      assertEquals(0, queued.runAttempt)

      runOnlyPersistedBackup(jobs, queued.id)
      await("interrupted upload did not persist its retry") { jobs.getJobSpec(queued.id)?.takeIf { it.runAttempt > queued.runAttempt } }
      val media = checkNotNull(File(pending, "media").listFiles()).single()
      val main = File(pending, "main")
      val pointers = EncryptedBackupReader.createForLocalOrLinking(
        SignalStore.backup.messageBackupKey,
        SignalStore.account.requireAci(),
        main.length(),
        main::inputStream
      ).use { reader ->
        val message = reader.asSequence().mapNotNull { it.chatItem?.standardMessage }.single { it.text?.body == "Restart proof" }
        message.attachments.associate { item -> item.pointer?.fileName to item.pointer?.locatorInfo }
      }
      val photo = checkNotNull(pointers.getValue("restart-photo.jpg"))
      val name = MediaName.forLocalBackupFilename(checkNotNull(photo.plaintextHash).toByteArray(), checkNotNull(photo.localKey).toByteArray())
      assertEquals(name.name, media.name)
      val video = checkNotNull(pointers.getValue("restart-video.mp4"))
      assertNull(video.plaintextHash)
      assertNull(video.transitCdnKey)

      val mainHash = Hex.toStringCondensed(CryptoUtil.sha256(main.readBytes()))
      assertTrue(BarkupClient(offer.api, credentials.token, http).snapshots().isEmpty())
      checkpoint.writeText(listOf(Process.myPid(), queued.id, expected, media.name, mainHash).joinToString("\n"))
    }
  }

  @Test
  fun resumeManualBackupInNewProcess() {
    val (oldPid, jobId, serialized, mediaName, mainHash) = checkpoint.readLines()
    assertNotEquals(oldPid.toInt(), Process.myPid())
    val jobs = JobDatabase.getInstance(app)
    val persisted = checkNotNull(jobs.getJobSpec(jobId))
    assertEquals(serialized, persisted.serializedData!!.toString(Charsets.US_ASCII))
    assertTrue(persisted.runAttempt > 0)

    val account = checkNotNull(CollieRemoteArchiveJob.account())
    val enrollment = checkNotNull(SignalStore.collieBarkup.enrollment(account))
    assertEquals("127.0.0.1", enrollment.api.host)
    try {
      withLoopbackClient(interruptPublish = false) { http ->
        val success = CountDownLatch(1)
        val listener = JobTracker.JobListener { _, state -> if (state == JobTracker.JobState.SUCCESS) success.countDown() }
        AppDependencies.jobManager.addListener(JobTracker.JobFilter { it.id == jobId }, listener)
        try {
          runOnlyPersistedBackup(jobs, jobId)
          assertTrue("The original manual job did not finish", success.await(60, TimeUnit.SECONDS))
        } finally {
          AppDependencies.jobManager.removeListener(listener)
        }
        assertNull(jobs.getJobSpec(jobId))
        val client = BarkupClient(enrollment.api, enrollment.token, http)
        val timestamp = client.snapshots().single()
        val manifest = readMember(http, enrollment.api.toString(), enrollment.token, timestamp, "files")
        val media = ArchivedFilesReader(manifest.inputStream()).use { it.asSequence().map { frame -> frame.mediaName }.toList() }
        assertEquals(listOf(mediaName), media)
        val main = readMember(http, enrollment.api.toString(), enrollment.token, timestamp, "main")
        assertEquals(mainHash, Hex.toStringCondensed(CryptoUtil.sha256(main)))
        assertFalse(pending.exists())
      }
    } finally {
      CollieRemoteArchiveJob.disconnect()
      checkpoint.delete()
    }
  }

  private fun runOnlyPersistedBackup(jobs: JobDatabase, jobId: String) {
    // The test enables networking for the loopback Barkup client. Remove jobs
    // created by synthetic registration before allowing the job runners to start.
    val manager = AppDependencies.jobManager
    manager.flush()
    jobs.getAllMatchingFilter { it.id != jobId }.forEach { manager.cancel(it.id) }
    manager.flush()
    assertEquals(listOf(jobId), jobs.getAllMatchingFilter { true }.map { it.id })
    (app as SignalInstrumentationApplicationContext).beginJobLoopForTests()
  }

  private fun readMember(http: OkHttpClient, api: String, token: String, timestamp: String, member: String): ByteArray {
    val request = Request.Builder().url("${api.trimEnd('/')}/snapshots/$timestamp/$member")
      .header("Authorization", "Bearer $token").build()
    http.newCall(request).execute().use {
      assertEquals(200, it.code)
      return checkNotNull(it.body).bytes()
    }
  }

  private fun <T : Any> await(message: String, until: () -> T?): T {
    val deadline = SystemClock.elapsedRealtime() + 30_000
    while (SystemClock.elapsedRealtime() < deadline) {
      until()?.let { return it }
      SystemClock.sleep(50)
    }
    error(message)
  }

  private fun withLoopbackClient(interruptPublish: Boolean, block: (OkHttpClient) -> Unit) {
    val enabled = Networking.isEnabled
    val proxy = Networking.socksProxy
    val cert = File(input, "ca.pem").inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
    val keys = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null); setCertificateEntry("barkup-restart", cert) }
    val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }
      .trustManagers.filterIsInstance<X509TrustManager>().single()
    val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
    Networking.isEnabled = true
    Networking.socksProxy = null
    try {
      val http = BarkupClient.newHttpClient().newBuilder()
        .sslSocketFactory(tls.socketFactory, trust)
        .addInterceptor { chain ->
          val request = chain.request()
          check(request.url.host == "127.0.0.1")
          if (interruptPublish && request.method == "POST" && request.url.pathSegments.getOrNull(1) == "snapshots") {
            throw IOException("Injected interruption before publishing the staged snapshot")
          }
          chain.proceed(request)
        }.build()

      mockkObject(BarkupClient.Companion)
      try {
        every { BarkupClient.newHttpClient() } returns http
        assertTrue("Loopback network unavailable", NetworkConstraint.isMet(app))
        block(http)
      } finally {
        unmockkObject(BarkupClient.Companion)
      }
    } finally {
      Networking.socksProxy = proxy
      Networking.isEnabled = enabled
    }
  }
}
