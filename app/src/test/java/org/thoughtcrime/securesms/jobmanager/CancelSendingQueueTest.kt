/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.jobmanager

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.database.AttachmentId
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.database.JobDatabase
import org.thoughtcrime.securesms.database.SendCancellation
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.jobmanager.impl.MasterSecretConstraint
import org.thoughtcrime.securesms.jobs.AttachmentCopyJob
import org.thoughtcrime.securesms.jobs.FastJobStorage
import org.thoughtcrime.securesms.jobs.IndividualSendJobV2
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import java.util.concurrent.FutureTask

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class CancelSendingQueueTest {
  @get:Rule val recipients = RecipientTestRule()

  private val application get() = ApplicationProvider.getApplicationContext<Application>()
  private val database = mockk<JobDatabase>(relaxed = true)
  private val storage = FastJobStorage(database)

  @Before
  fun setUp() {
    mockkObject(CollieFlags)
    every { CollieFlags.cancelSending } returns true
    every { RemoteConfig.regularDeleteThreshold } returns 86_400L
    every { RemoteConfig.adminDeleteThreshold } returns 86_400L
  }

  @After
  fun tearDown() {
    unmockkObject(CollieFlags)
  }

  @Test
  fun runningTextCanceledBeforeLookupReleasesDependentMediaSend() {
    val contact = recipients.createRecipient("Casey")
    val recipient = Recipient.resolved(contact)
    val first = recipients.insertOutgoingMessage(contact, sentTimeMillis = 100)
    val second = recipients.insertOutgoingMessage(contact, sentTimeMillis = 101)
    val text = IndividualSendJobV2(first, recipient, false, false)
    val media = IndividualSendJobV2(second, recipient, true, false)
    val constraints = mockk<ConstraintInstantiator>()
    every { constraints.instantiate(any()) } returns mockk { every { isMet } returns true }
    val controller = JobController(
      application, storage, JobInstantiator(mapOf(IndividualSendJobV2.KEY to IndividualSendJobV2.Factory())),
      constraints, JobTracker(), mockk(relaxed = true), mockk(relaxed = true), {}, 0, 0, 1, emptyList()
    )
    val manager = mockk<JobManager>()
    every { AppDependencies.jobManager } returns manager
    every { manager.findMinimalJobs(any()) } answers { controller.findMinimalJobs(firstArg()) }
    every { manager.getJobSpecs(any()) } answers { controller.getJobSpecs(firstArg()) }
    every { manager.completeIfPending(any()) } answers { controller.completeIfPending(firstArg()) }
    controller.submitJobWithExistingDependencies(text, emptyList(), null)
    controller.submitJobWithExistingDependencies(media, emptyList(), text.parameters.queue)
    assertEquals(media.id, storage.getDependencySpecsThatDependOnJob(text.id).single().jobId)
    assertNull(storage.getNextEligibleJob(Long.MAX_VALUE) { it.id == media.id })

    every { recipients.signalStore.account.aciPreKeys.lastSignedPreKeyRotationTime } returns System.currentTimeMillis()
    every { recipients.signalStore.account.pniPreKeys.lastSignedPreKeyRotationTime } returns System.currentTimeMillis()
    every { recipients.signalStore.misc.isClientDeprecated } answers {
      // The runner already claimed the job and passed its initial stop check.
      assertEquals(SendCancellation.Outcome.CANCELED, SendCancellation.cancel(SignalDatabase.messages.getMessageRecord(first)))
      false
    }
    JobRunner(application, "text-only", controller, { it.id == text.id }, 1).run()

    assertNull(SignalDatabase.messages.getMessageRecordOrNull(first))
    assertEquals(media.id, storage.getNextEligibleJob(Long.MAX_VALUE) { true }?.id)
    assertTrue(SignalDatabase.messages.getMessageRecord(second).isPending)
  }

  @Test
  fun workerEnqueuePersistsBroadcastCopyBeforeMessageTransactionCommits() {
    val task = FutureTask {
      val config = JobManager.Configuration.Builder()
        .setJobStorage(storage)
        .setConstraintFactories(mapOf(MasterSecretConstraint.KEY to MasterSecretConstraint.Factory(application)))
        .setJobMigrator(JobMigrator(1, 1, emptyList()))
        .build()
      val manager = JobManager(application, config)
      try {
        every { AppDependencies.jobManager } returns manager
        val source = AttachmentId(10)
        val copy = AttachmentCopyJob(source, listOf(AttachmentId(11)))
        SignalDatabase.runInTransaction {
          // MediaUploadRepository supplies a background executor. Match the exact add overload.
          manager.add(copy, listOf("completed-preupload"))
          verify { database.insertJobs(match { it.single().jobSpec.id == copy.id }) }
          assertEquals(setOf(source), SendCancellation.copySources())
        }
      } finally {
        manager.shutdown(1000)
      }
    }
    Thread(task, "broadcast-worker").start()
    task.get()
  }
}
