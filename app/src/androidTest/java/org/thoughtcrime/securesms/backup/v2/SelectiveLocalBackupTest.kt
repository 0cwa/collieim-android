/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.backup.v2

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.core.models.backup.MediaName
import org.signal.core.util.Base64.decodeBase64OrThrow
import org.signal.core.util.Result
import org.signal.core.util.Stopwatch
import org.signal.libsignal.zkgroup.profiles.ProfileKey
import org.thoughtcrime.securesms.attachments.PointerAttachment
import org.thoughtcrime.securesms.backup.v2.local.ArchiveFileSystem
import org.thoughtcrime.securesms.backup.v2.local.BackupMediaSelection
import org.thoughtcrime.securesms.backup.v2.local.LocalArchiver
import org.thoughtcrime.securesms.database.AttachmentTable
import org.thoughtcrime.securesms.database.MessageType
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobs.RestoreLocalAttachmentJob
import org.thoughtcrime.securesms.jobs.protos.RestoreLocalAttachmentJobData
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.testing.SignalActivityRule
import org.whispersystems.signalservice.api.messages.SignalServiceAttachmentPointer
import org.whispersystems.signalservice.api.messages.SignalServiceAttachmentRemoteId
import java.nio.file.Files
import java.util.Optional

@RunWith(AndroidJUnit4::class)
class SelectiveLocalBackupTest {
  @get:Rule val harness = SignalActivityRule(othersCount = 1, networkEnabled = false)

  @Test
  fun mixedBackupRestoresTextCaptionsAndOnlySelectedBytes() = runBlocking {
    val fixtures = listOf(
      Media("image/jpeg", "photo.jpg", byteArrayOf(1, 2, 3)),
      Media("video/mp4", "video.mp4", byteArrayOf(4, 5, 6)),
      Media("audio/ogg", "audio.ogg", byteArrayOf(7, 8, 9)),
      Media("application/pdf", "file.pdf", byteArrayOf(10, 11, 12))
    )
    val timestamp = System.currentTimeMillis()
    val pointers = fixtures.map { it.pointer() }
    val inserted = SignalDatabase.messages.insertMessageInbox(
      IncomingMessage(
        type = MessageType.NORMAL,
        from = harness.others.single(),
        sentTimeMillis = timestamp,
        serverTimeMillis = timestamp,
        receivedTimeMillis = timestamp,
        body = "Mixed media message",
        attachments = pointers
      )
    ).get()
    pointers.zip(fixtures).forEach { (pointer, fixture) ->
      val attachmentId = inserted.insertedAttachments!![pointer]!!
      SignalDatabase.attachments.setTransferState(inserted.messageId, attachmentId, AttachmentTable.TRANSFER_PROGRESS_STARTED)
      SignalDatabase.attachments.finalizeAttachmentAfterDownload(inserted.messageId, attachmentId, fixture.bytes.inputStream())
    }

    val directory = Files.createTempDirectory(harness.context.cacheDir.toPath(), "selective-backup").toFile()
    try {
      val archive = ArchiveFileSystem.fromFile(harness.context, directory)
      val snapshot = checkNotNull(archive.createSnapshot())
      val selection = BackupMediaSelection.fromMask(0).toggle(BackupMediaSelection.Category.PHOTOS)
      assertTrue(LocalArchiver.export(snapshot, archive.filesFileSystem, Stopwatch("selective-round-trip"), selection) is Result.Success)
      val files = archive.filesFileSystem.allFiles()
      assertEquals(1, files.size)

      val liveAttachments = SignalDatabase.attachments.getAttachmentsForMessage(inserted.messageId)
      assertEquals(fixtures.size, liveAttachments.size)
      fixtures.forEach { fixture ->
        val attachment = liveAttachments.single { it.fileName == fixture.name }
        assertFalse(attachment.isLocallyRemoved)
        SignalDatabase.attachments.getAttachmentStream(attachment.attachmentId, 0).use {
          assertArrayEquals(fixture.bytes, it.readBytes())
        }
      }

      val self = BackupRepository.SelfData(
        SignalStore.account.requireAci(),
        SignalStore.account.requirePni(),
        SignalStore.account.e164,
        ProfileKey(checkNotNull(harness.self.profileKey))
      )
      val key = SignalStore.backup.messageBackupKey
      assertTrue(LocalArchiver.import(snapshot, self, key) { it() } is Result.Success)
      val message = SignalDatabase.messages.getMessagesBySentTimestamp(timestamp).single()
      assertEquals("Mixed media message", message.body)
      val restored = SignalDatabase.attachments.getAttachmentsForMessage(message.id)
      assertEquals(fixtures.size, restored.size)
      fixtures.forEach { fixture ->
        val attachment = restored.single { it.fileName == fixture.name }
        assertEquals(fixture.caption, attachment.caption)
        if (fixture.type == "image/jpeg") {
          val withMetadata = checkNotNull(SignalDatabase.attachments.getAttachmentWithMetadata(attachment.attachmentId))
          val localKey = checkNotNull(withMetadata.metadata?.localBackupKey)
          val hash = checkNotNull(withMetadata.dataHash).decodeBase64OrThrow()
          val file = files.getValue(MediaName.forLocalBackupFilename(hash, localKey.key).name)
          val state = RestoreLocalAttachmentJobData(
            attachmentId = attachment.attachmentId.id,
            messageId = message.id,
            fileUri = file.documentFile.uri.toString(),
            fileSize = file.size
          )
          val restore = RestoreLocalAttachmentJob.Factory().create(Job.Parameters.Builder().build(), state.encode())
          restore.setContext(harness.context)
          assertTrue(restore.run().isSuccess)
          SignalDatabase.attachments.getAttachmentStream(attachment.attachmentId, 0).use {
            assertArrayEquals(fixture.bytes, it.readBytes())
          }
        } else {
          assertEquals(AttachmentTable.TRANSFER_PROGRESS_PERMANENT_FAILURE, attachment.transferState)
        }
      }
    } finally {
      directory.deleteRecursively()
    }
  }

  private data class Media(val type: String, val name: String, val bytes: ByteArray) {
    val caption = "Caption for $name"

    fun pointer() = PointerAttachment.forPointer(
      Optional.of(
        SignalServiceAttachmentPointer(
          cdnNumber = 3,
          remoteId = SignalServiceAttachmentRemoteId.V4(name),
          contentType = type,
          key = ByteArray(64) { 1 },
          size = Optional.of(bytes.size),
          preview = Optional.empty(),
          width = 0,
          height = 0,
          digest = Optional.empty(),
          incrementalDigest = Optional.empty(),
          incrementalMacChunkSize = 0,
          fileName = Optional.of(name),
          voiceNote = false,
          isBorderless = false,
          isGif = false,
          caption = Optional.of(caption),
          blurHash = Optional.empty(),
          uploadTimestamp = 0,
          uuid = null
        )
      )
    ).get()
  }
}
