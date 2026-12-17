package org.thoughtcrime.securesms.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.core.database.update
import org.signal.core.models.ServiceId
import org.signal.core.models.database.AttachmentId
import org.signal.core.models.media.SentMediaQuality
import org.signal.core.models.media.TransformProperties
import org.signal.core.util.Base64
import org.signal.core.util.Util
import org.signal.core.util.readFully
import org.signal.core.util.stream.LimitedInputStream
import org.thoughtcrime.securesms.attachments.Cdn
import org.thoughtcrime.securesms.attachments.PointerAttachment
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobs.BackfillDigestsForDataFileJob
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.mms.MediaStream
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.mms.QuoteMissingState
import org.thoughtcrime.securesms.mms.QuoteModel
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.util.MediaUtil
import org.whispersystems.signalservice.internal.crypto.PaddingInputStream
import java.io.File
import java.util.UUID
import kotlin.random.Random
import kotlin.time.Duration.Companion.days

/**
 * Collection of [AttachmentTable] tests focused around deduping logic.
 */
@RunWith(AndroidJUnit4::class)
class AttachmentTableTest_deduping {

  companion object {
    val DATA_A = byteArrayOf(1, 2, 3)
    val DATA_A_COMPRESSED = byteArrayOf(4, 5, 6)
    val DATA_A_HASH = byteArrayOf(1, 1, 1)

    val DATA_B = byteArrayOf(7, 8, 9)

    val DATA_C_JPEG = Base64.decode("/9j/4AAQSkZJRgABAQEBLAEsAAD/2wBDAAMCAgMCAgMDAwMEAwMEBQgFBQQEBQoHBwYIDAoMDAsKCwsNDhIQDQ4RDgsLEBYQERMUFRUVDA8XGBYUGBIUFRT/2wBDAQMEBAUEBQkFBQkUDQsNFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBT/wgARCAAKAAoDAREAAhEBAxEB/8QAFQABAQAAAAAAAAAAAAAAAAAAAAb/xAAWAQEBAQAAAAAAAAAAAAAAAAAABgf/2gAMAwEAAhADEAAAAY/ZpAAf/8QAFBABAAAAAAAAAAAAAAAAAAAAIP/aAAgBAQABBQIf/8QAFBEBAAAAAAAAAAAAAAAAAAAAIP/aAAgBAwEBPwEf/8QAFBEBAAAAAAAAAAAAAAAAAAAAIP/aAAgBAgEBPwEf/8QAFBABAAAAAAAAAAAAAAAAAAAAIP/aAAgBAQAGPwIf/8QAFBABAAAAAAAAAAAAAAAAAAAAIP/aAAgBAQABPyEf/9oADAMBAAIAAwAAABBtv//EABQRAQAAAAAAAAAAAAAAAAAAACD/2gAIAQMBAT8QH//EABQRAQAAAAAAAAAAAAAAAAAAACD/2gAIAQIBAT8QH//EABQQAQAAAAAAAAAAAAAAAAAAACD/2gAIAQEAAT8QH//Z")
  }

  @Before
  fun setUp() {
    SignalStore.account.setAci(ServiceId.ACI.from(UUID.randomUUID()))
    SignalStore.account.setPni(ServiceId.PNI.from(UUID.randomUUID()))
    SignalStore.account.setE164("+15558675309")

    SignalDatabase.attachments.deleteAllAttachments()
  }

  /**
   * Creates two different files with different data. Should not dedupe.
   */
  @Test
  fun differentFiles() {
    test {
      val id1 = insertWithData(DATA_A)
      val id2 = insertWithData(DATA_B)

      assertDataFilesAreDifferent(id1, id2)
    }
  }

  /**
   * Inserts files with identical data but with transform properties that make them incompatible. Should not dedupe.
   */
  @Test
  fun identicalFiles_incompatibleTransforms() {
    // Non-matching qualities
    test {
      val id1 = insertWithData(DATA_A, TransformProperties(sentMediaQuality = SentMediaQuality.STANDARD.code))
      val id2 = insertWithData(DATA_A, TransformProperties(sentMediaQuality = SentMediaQuality.HIGH.code))

      assertDataFilesAreDifferent(id1, id2)
      assertDataHashStartMatches(id1, id2)
    }

    // Non-matching video trim flag
    test {
      val id1 = insertWithData(DATA_A, TransformProperties())
      val id2 = insertWithData(DATA_A, TransformProperties(videoTrim = true))

      assertDataFilesAreDifferent(id1, id2)
      assertDataHashStartMatches(id1, id2)
    }

    // Non-matching video trim start time
    test {
      val id1 = insertWithData(DATA_A, TransformProperties(videoTrim = true, videoTrimStartTimeUs = 1, videoTrimEndTimeUs = 2))
      val id2 = insertWithData(DATA_A, TransformProperties(videoTrim = true, videoTrimStartTimeUs = 0, videoTrimEndTimeUs = 2))

      assertDataFilesAreDifferent(id1, id2)
      assertDataHashStartMatches(id1, id2)
    }

    // Non-matching video trim end time
    test {
      val id1 = insertWithData(DATA_A, TransformProperties(videoTrim = true, videoTrimStartTimeUs = 0, videoTrimEndTimeUs = 1))
      val id2 = insertWithData(DATA_A, TransformProperties(videoTrim = true, videoTrimStartTimeUs = 0, videoTrimEndTimeUs = 2))

      assertDataFilesAreDifferent(id1, id2)
      assertDataHashStartMatches(id1, id2)
    }

    // Non-matching muted flag
    test {
      val id1 = insertWithData(DATA_A, TransformProperties())
      val id2 = insertWithData(DATA_A, TransformProperties(videoMuted = true))

      assertDataFilesAreDifferent(id1, id2)
      assertDataHashStartMatches(id1, id2)
    }

    // Non-matching muted flag, otherwise-identical trims
    test {
      val id1 = insertWithData(DATA_A, TransformProperties(videoTrim = true, videoTrimStartTimeUs = 1, videoTrimEndTimeUs = 2))
      val id2 = insertWithData(DATA_A, TransformProperties(videoTrim = true, videoTrimStartTimeUs = 1, videoTrimEndTimeUs = 2, videoMuted = true))

      assertDataFilesAreDifferent(id1, id2)
      assertDataHashStartMatches(id1, id2)
    }

    // Non-matching muted flag, otherwise-identical high quality
    test {
      val id1 = insertWithData(DATA_A, TransformProperties(sentMediaQuality = SentMediaQuality.HIGH.code))
      val id2 = insertWithData(DATA_A, TransformProperties(sentMediaQuality = SentMediaQuality.HIGH.code, videoMuted = true))

      assertDataFilesAreDifferent(id1, id2)
      assertDataHashStartMatches(id1, id2)
    }
  }

  /**
   * Inserts files with identical data and compatible transform properties. Should dedupe.
   */
  @Test
  fun identicalFiles_compatibleTransforms() {
    test {
      val id1 = insertWithData(DATA_A)
      val id2 = insertWithData(DATA_A)

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashStartMatches(id1, id2)
      assertSkipTransform(id1, false)
      assertSkipTransform(id2, false)
    }

    test {
      val id1 = insertWithData(DATA_A, TransformProperties(sentMediaQuality = SentMediaQuality.STANDARD.code))
      val id2 = insertWithData(DATA_A, TransformProperties(sentMediaQuality = SentMediaQuality.STANDARD.code))

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashStartMatches(id1, id2)
      assertSkipTransform(id1, false)
      assertSkipTransform(id2, false)
    }

    test {
      val id1 = insertWithData(DATA_A, TransformProperties(sentMediaQuality = SentMediaQuality.HIGH.code))
      val id2 = insertWithData(DATA_A, TransformProperties(sentMediaQuality = SentMediaQuality.HIGH.code))

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashStartMatches(id1, id2)
      assertSkipTransform(id1, false)
      assertSkipTransform(id2, false)
    }

    test {
      val id1 = insertWithData(DATA_A, TransformProperties(videoTrim = true, videoTrimStartTimeUs = 1, videoTrimEndTimeUs = 2))
      val id2 = insertWithData(DATA_A, TransformProperties(videoTrim = true, videoTrimStartTimeUs = 1, videoTrimEndTimeUs = 2))

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashStartMatches(id1, id2)
      assertSkipTransform(id1, false)
      assertSkipTransform(id2, false)
    }

    test {
      val id1 = insertWithData(DATA_A, TransformProperties(videoMuted = true))
      val id2 = insertWithData(DATA_A, TransformProperties(videoMuted = true))

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashStartMatches(id1, id2)
      assertSkipTransform(id1, false)
      assertSkipTransform(id2, false)
    }
  }

  /**
   * Walks through various scenarios where files are compressed and uploaded.
   */
  @Test
  fun compressionAndUploads() {
    // Matches after the first is compressed, skip transform properly set
    test {
      val id1 = insertWithData(DATA_A)
      compress(id1, DATA_A_COMPRESSED)

      val id2 = insertWithData(DATA_A)

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashStartMatches(id1, id2)
      assertSkipTransform(id1, true)
      assertSkipTransform(id2, true)
    }

    // Matches after the first is uploaded, skip transform and ending hash properly set
    test {
      val id1 = insertWithData(DATA_A)
      compress(id1, DATA_A_COMPRESSED)
      upload(id1)

      val id2 = insertWithData(DATA_A)

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashStartMatches(id1, id2)
      assertDataHashEndMatches(id1, id2)
      assertSkipTransform(id1, true)
      assertSkipTransform(id2, true)
      assertRemoteFieldsMatch(id1, id2)
      assertArchiveFieldsMatch(id1, id2)
    }

    // Mimics sending two files at once. Ensures all fields are kept in sync as we compress and upload.
    test {
      val id1 = insertWithData(DATA_A)
      val id2 = insertWithData(DATA_A)

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashStartMatches(id1, id2)
      assertSkipTransform(id1, false)
      assertSkipTransform(id2, false)

      compress(id1, DATA_A_COMPRESSED)

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashStartMatches(id1, id2)
      assertSkipTransform(id1, true)
      assertSkipTransform(id2, true)

      upload(id1)

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashStartMatches(id1, id2)
      assertDataHashEndMatches(id1, id2)
      assertRemoteFieldsMatch(id1, id2)
      assertArchiveFieldsMatch(id1, id2)
    }

    // Re-use the upload when uploaded recently
    test {
      val id1 = insertWithData(DATA_A)
      compress(id1, DATA_A_COMPRESSED)
      upload(id1, uploadTimestamp = System.currentTimeMillis())

      val id2 = insertWithData(DATA_A)

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashStartMatches(id1, id2)
      assertDataHashEndMatches(id1, id2)
      assertRemoteFieldsMatch(id1, id2)
      assertArchiveFieldsMatch(id1, id2)
      assertSkipTransform(id1, true)
      assertSkipTransform(id2, true)
    }

    // Do not re-use old uploads
    test {
      val id1 = insertWithData(DATA_A)
      compress(id1, DATA_A_COMPRESSED)
      upload(id1, uploadTimestamp = System.currentTimeMillis() - 100.days.inWholeMilliseconds)

      val id2 = insertWithData(DATA_A)

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashStartMatches(id1, id2)
      assertDataHashEndMatches(id1, id2)
      assertSkipTransform(id1, true)
      assertSkipTransform(id2, true)

      assertDoesNotHaveRemoteFields(id2)

      upload(id2)

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashStartMatches(id1, id2)
      assertDataHashEndMatches(id1, id2)
      assertSkipTransform(id1, true)
      assertSkipTransform(id2, true)
      assertRemoteFieldsMatch(id1, id2)
    }

    // This isn't so much "desirable behavior" as it is documenting how things work.
    // If an attachment is compressed but not uploaded yet, it will have a DATA_HASH_START that doesn't match the actual file content.
    // This means that if we insert a new attachment with data that matches the compressed data, we won't find a match.
    // This is ok because we don't allow forwarding unsent messages, so the chances of the user somehow sending a file that matches data we compressed are very low.
    // What *is* more common is that the user may send DATA_A again, and in this case we will still catch the dedupe (which is already tested above).
    test {
      val id1 = insertWithData(DATA_A)
      compress(id1, DATA_A_COMPRESSED)

      val id2 = insertWithData(DATA_A_COMPRESSED)

      assertDataFilesAreDifferent(id1, id2)
    }

    // This represents what would happen if you forward an already-send compressed attachment. We should match, skip transform, and skip upload.
    test {
      val id1 = insertWithData(DATA_A)
      compress(id1, DATA_A_COMPRESSED)
      upload(id1, uploadTimestamp = System.currentTimeMillis())

      val id2 = insertWithData(DATA_A_COMPRESSED)

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashEndMatches(id1, id2)
      assertSkipTransform(id1, true)
      assertSkipTransform(id1, true)
      assertRemoteFieldsMatch(id1, id2)
      assertArchiveFieldsMatch(id1, id2)
    }

    // This represents what would happen if you edited a video, sent it, then forwarded it. We should match, skip transform, and skip upload.
    test {
      val id1 = insertWithData(DATA_A, TransformProperties(videoTrim = true, videoTrimStartTimeUs = 1, videoTrimEndTimeUs = 2))
      compress(id1, DATA_A_COMPRESSED)
      upload(id1, uploadTimestamp = System.currentTimeMillis())

      val id2 = insertWithData(DATA_A_COMPRESSED)

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashEndMatches(id1, id2)
      assertSkipTransform(id1, true)
      assertSkipTransform(id1, true)
      assertRemoteFieldsMatch(id1, id2)
      assertArchiveFieldsMatch(id1, id2)
    }

    // This represents what would happen if you edited a video, sent it, then forwarded it, but *edited the forwarded video*. We should not dedupe.
    test {
      val id1 = insertWithData(DATA_A, TransformProperties(videoTrim = true, videoTrimStartTimeUs = 1, videoTrimEndTimeUs = 2))
      compress(id1, DATA_A_COMPRESSED)
      upload(id1, uploadTimestamp = System.currentTimeMillis())

      val id2 = insertWithData(DATA_A_COMPRESSED, TransformProperties(videoTrim = true, videoTrimStartTimeUs = 1, videoTrimEndTimeUs = 2))

      assertDataFilesAreDifferent(id1, id2)
      assertSkipTransform(id1, true)
      assertSkipTransform(id2, false)
      assertDoesNotHaveRemoteFields(id2)
    }

    // This represents what would happen if you sent a video, then forwarded it, but *muted the forwarded video*. We should not dedupe.
    test {
      val id1 = insertWithData(DATA_A)
      compress(id1, DATA_A_COMPRESSED)
      upload(id1, uploadTimestamp = System.currentTimeMillis())

      val id2 = insertWithData(DATA_A_COMPRESSED, TransformProperties(videoMuted = true))

      assertDataFilesAreDifferent(id1, id2)
      assertSkipTransform(id1, true)
      assertSkipTransform(id2, false)
      assertDoesNotHaveRemoteFields(id2)
    }

    // Muting a video means it must be transcoded, so the compressed output of a muted send must not be re-used by a
    // later, unmuted send of the same source data.
    test {
      val id1 = insertWithData(DATA_A, TransformProperties(videoMuted = true))
      compress(id1, DATA_A_COMPRESSED)
      upload(id1, uploadTimestamp = System.currentTimeMillis())

      val id2 = insertWithData(DATA_A)

      assertDataFilesAreDifferent(id1, id2)
      assertSkipTransform(id1, true)
      assertSkipTransform(id2, false)
      assertDoesNotHaveRemoteFields(id2)
    }

    // This represents what would happen if you sent an image using standard quality, then forwarded it using high quality.
    // Since you're forwarding, it doesn't matter if the new thing has a higher quality, we should still match and skip transform.
    test {
      val id1 = insertWithData(DATA_A, TransformProperties(sentMediaQuality = SentMediaQuality.STANDARD.code))
      compress(id1, DATA_A_COMPRESSED)
      upload(id1, uploadTimestamp = System.currentTimeMillis())

      val id2 = insertWithData(DATA_A_COMPRESSED, TransformProperties(sentMediaQuality = SentMediaQuality.HIGH.code))

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashEndMatches(id1, id2)
      assertSkipTransform(id1, true)
      assertSkipTransform(id1, true)
      assertRemoteFieldsMatch(id1, id2)
      assertArchiveFieldsMatch(id1, id2)
    }

    // This represents what would happen if you sent an image using high quality, then forwarded it using standard quality.
    // Since you're forwarding, it doesn't matter if the new thing has a lower quality, we should still match and skip transform.
    test {
      val id1 = insertWithData(DATA_A, TransformProperties(sentMediaQuality = SentMediaQuality.HIGH.code))
      compress(id1, DATA_A_COMPRESSED)
      upload(id1, uploadTimestamp = System.currentTimeMillis())

      val id2 = insertWithData(DATA_A_COMPRESSED, TransformProperties(sentMediaQuality = SentMediaQuality.STANDARD.code))

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashEndMatches(id1, id2)
      assertSkipTransform(id1, true)
      assertSkipTransform(id1, true)
      assertRemoteFieldsMatch(id1, id2)
      assertArchiveFieldsMatch(id1, id2)
    }

    // Make sure that files marked as unhashable are all updated together
    test {
      val id1 = insertWithData(DATA_A)
      val id2 = insertWithData(DATA_A)
      upload(id1)
      upload(id2)
      clearHashes(id1)
      clearHashes(id2)

      val file = dataFile(id1)
      SignalDatabase.attachments.markDataFileAsUnhashable(file)

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashEndMatches(id1, id2)

      val dataFileInfo = SignalDatabase.attachments.getDataFileInfo(id1)!!
      assertTrue(dataFileInfo.hashEnd!!.startsWith("UNHASHABLE-"))
    }
  }

  @Test
  fun downloads() {
    // Normal attachment download that dupes with an existing attachment
    test {
      val id1 = insertWithData(DATA_A)
      upload(id1)

      val id2 = insertUndownloadedPlaceholder()
      download(id2, DATA_A)

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashEndMatches(id1, id2)
      assertRemoteFieldsMatch(id1, id2)
      assertArchiveFieldsMatch(id1, id2)
    }

    // Attachment download that dupes with an existing attachment, but has bad padding
    test {
      val id1 = insertWithData(DATA_A)
      upload(id1)

      val id2 = insertUndownloadedPlaceholder()
      download(id2, DATA_A, properPadding = false)

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashEndMatches(id1, id2)
      assertRemoteFieldsMatch(id1, id2)
      assertArchiveFieldsMatch(id1, id2)
    }
  }

  /**
   * Various deletion scenarios to ensure that duped files don't deleted while there's still references.
   */
  @Test
  fun deletions() {
    // Delete original then dupe
    test {
      val id1 = insertWithData(DATA_A)
      val id2 = insertWithData(DATA_A)
      val dataFile = dataFile(id1)

      assertDataFilesAreTheSame(id1, id2)

      delete(id1)

      assertDeleted(id1)
      assertRowAndFileExists(id2)
      assertTrue(dataFile.exists())

      delete(id2)

      assertDeleted(id2)
      assertFalse(dataFile.exists())
    }

    // Delete dupe then original
    test {
      val id1 = insertWithData(DATA_A)
      val id2 = insertWithData(DATA_A)
      val dataFile = dataFile(id1)

      assertDataFilesAreTheSame(id1, id2)

      delete(id2)
      assertDeleted(id2)
      assertRowAndFileExists(id1)
      assertTrue(dataFile.exists())

      delete(id1)
      assertDeleted(id1)
      assertFalse(dataFile.exists())
    }

    // Delete original after it was compressed
    test {
      val id1 = insertWithData(DATA_A)
      compress(id1, DATA_A_COMPRESSED)

      val id2 = insertWithData(DATA_A)

      delete(id1)

      assertDeleted(id1)
      assertRowAndFileExists(id2)
      assertSkipTransform(id2, true)
    }

    // Quotes are weak references and should not prevent us from deleting the file
    test {
      val id1 = insertWithData(DATA_A)
      val id2 = insertQuote(id1)

      val dataFile = dataFile(id1)

      delete(id1)
      assertDeleted(id1)
      assertRowExists(id2)
      assertFalse(dataFile.exists())
    }
  }

  @Test
  fun quotes() {
    // Basic quote deduping
    test {
      val targetAttachment1 = insertWithData(DATA_C_JPEG)
      val quoteAttachment1 = insertQuote(targetAttachment1)
      val quoteAttachment2 = insertQuote(targetAttachment1)

      assertDataFilesAreTheSame(quoteAttachment1, quoteAttachment2)
      assertDataHashStartMatches(quoteAttachment1, quoteAttachment2)
    }

    // Making sure remote fields carry
    test {
      val targetAttachment1 = insertWithData(DATA_C_JPEG)
      val quoteAttachment1 = insertQuote(targetAttachment1)
      upload(quoteAttachment1)

      val quoteAttachment2 = insertQuote(targetAttachment1)

      assertDataFilesAreTheSame(quoteAttachment1, quoteAttachment2)
      assertDataHashStartMatches(quoteAttachment1, quoteAttachment2)
      assertDataHashEndMatches(quoteAttachment1, quoteAttachment2)
      assertRemoteFieldsMatch(quoteAttachment1, quoteAttachment2)
      assertArchiveFieldsMatch(quoteAttachment1, quoteAttachment2)
    }
  }

  /**
   * Suite of tests around attachment file deduplication and migration backfills.
   */
  @Test
  fun backfillMissingRemoteKeys_preservesExistingRemoteAndArchiveIdentities() {
    test {
      val liveRemote = insertWithData(DATA_A)
      val archivedWithoutTransitPointer = insertWithData(DATA_A)
      val missingKey = insertWithData(DATA_A)
      upload(liveRemote)

      val liveKey = ByteArray(64) { 1 }
      val liveDigest = byteArrayOf(2, 3, 4)
      val liveIncrementalDigest = byteArrayOf(9, 10)
      val archivedKey = ByteArray(64) { 5 }
      val archivedDigest = byteArrayOf(6, 7, 8)
      val archivedIncrementalDigest = byteArrayOf(11, 12)

      SignalDatabase.attachments.writableDatabase.update(AttachmentTable.TABLE_NAME)
        .values(
          AttachmentTable.REMOTE_KEY to Base64.encodeWithPadding(liveKey),
          AttachmentTable.REMOTE_LOCATION to "live-location",
          AttachmentTable.REMOTE_DIGEST to liveDigest,
          AttachmentTable.REMOTE_INCREMENTAL_DIGEST to liveIncrementalDigest,
          AttachmentTable.REMOTE_INCREMENTAL_DIGEST_CHUNK_SIZE to 1024,
          AttachmentTable.CDN_NUMBER to Cdn.CDN_3.serialize(),
          AttachmentTable.ARCHIVE_TRANSFER_STATE to AttachmentTable.ArchiveTransferState.FINISHED.value,
          AttachmentTable.ARCHIVE_CDN to Cdn.CDN_3.cdnNumber,
          AttachmentTable.ARCHIVE_THUMBNAIL_TRANSFER_STATE to AttachmentTable.ArchiveTransferState.FINISHED.value
        )
        .where("${AttachmentTable.ID} = ?", liveRemote.id)
        .run()

      SignalDatabase.attachments.writableDatabase.update(AttachmentTable.TABLE_NAME)
        .values(
          AttachmentTable.REMOTE_KEY to Base64.encodeWithPadding(archivedKey),
          AttachmentTable.REMOTE_LOCATION to null,
          AttachmentTable.REMOTE_DIGEST to archivedDigest,
          AttachmentTable.REMOTE_INCREMENTAL_DIGEST to archivedIncrementalDigest,
          AttachmentTable.REMOTE_INCREMENTAL_DIGEST_CHUNK_SIZE to 512,
          AttachmentTable.CDN_NUMBER to Cdn.CDN_2.serialize(),
          AttachmentTable.ARCHIVE_TRANSFER_STATE to AttachmentTable.ArchiveTransferState.FINISHED.value,
          AttachmentTable.ARCHIVE_CDN to Cdn.CDN_2.cdnNumber,
          AttachmentTable.ARCHIVE_THUMBNAIL_TRANSFER_STATE to AttachmentTable.ArchiveTransferState.TEMPORARY_FAILURE.value
        )
        .where("${AttachmentTable.ID} = ?", archivedWithoutTransitPointer.id)
        .run()

      SignalDatabase.attachments.writableDatabase.update(AttachmentTable.TABLE_NAME)
        .values(
          AttachmentTable.REMOTE_KEY to null,
          AttachmentTable.REMOTE_LOCATION to null,
          AttachmentTable.REMOTE_DIGEST to null,
          AttachmentTable.REMOTE_INCREMENTAL_DIGEST to null,
          AttachmentTable.REMOTE_INCREMENTAL_DIGEST_CHUNK_SIZE to 0,
          AttachmentTable.ARCHIVE_TRANSFER_STATE to AttachmentTable.ArchiveTransferState.NONE.value,
          AttachmentTable.ARCHIVE_CDN to null,
          AttachmentTable.ARCHIVE_THUMBNAIL_TRANSFER_STATE to AttachmentTable.ArchiveTransferState.NONE.value
        )
        .where("${AttachmentTable.ID} = ?", missingKey.id)
        .run()

      val liveBefore = SignalDatabase.attachments.getAttachment(liveRemote)!!
      val archivedBefore = SignalDatabase.attachments.getAttachment(archivedWithoutTransitPointer)!!

      BackfillDigestsForDataFileJob(dataFile(liveRemote).absolutePath).run()

      val liveAfter = SignalDatabase.attachments.getAttachment(liveRemote)!!
      val archivedAfter = SignalDatabase.attachments.getAttachment(archivedWithoutTransitPointer)!!
      val missingAfter = SignalDatabase.attachments.getAttachment(missingKey)!!

      assertEquals(Base64.encodeWithPadding(liveKey), liveAfter.remoteKey)
      assertEquals("live-location", liveAfter.remoteLocation)
      assertArrayEquals(liveDigest, liveAfter.remoteDigest!!)
      assertArrayEquals(liveBefore.incrementalDigest!!, liveAfter.incrementalDigest!!)
      assertEquals(liveBefore.incrementalMacChunkSize, liveAfter.incrementalMacChunkSize)
      assertEquals(liveBefore.cdn, liveAfter.cdn)
      assertEquals(liveBefore.uploadTimestamp, liveAfter.uploadTimestamp)
      assertEquals(AttachmentTable.ArchiveTransferState.FINISHED, liveAfter.archiveTransferState)
      assertEquals(Cdn.CDN_3.cdnNumber, liveAfter.archiveCdn)
      assertEquals(liveBefore.archiveThumbnailTransferState, liveAfter.archiveThumbnailTransferState)

      assertEquals(Base64.encodeWithPadding(archivedKey), archivedAfter.remoteKey)
      assertNull(archivedAfter.remoteLocation)
      assertArrayEquals(archivedDigest, archivedAfter.remoteDigest!!)
      assertArrayEquals(archivedBefore.incrementalDigest!!, archivedAfter.incrementalDigest!!)
      assertEquals(archivedBefore.incrementalMacChunkSize, archivedAfter.incrementalMacChunkSize)
      assertEquals(archivedBefore.cdn, archivedAfter.cdn)
      assertEquals(archivedBefore.uploadTimestamp, archivedAfter.uploadTimestamp)
      assertEquals(AttachmentTable.ArchiveTransferState.FINISHED, archivedAfter.archiveTransferState)
      assertEquals(Cdn.CDN_2.cdnNumber, archivedAfter.archiveCdn)
      assertEquals(archivedBefore.archiveThumbnailTransferState, archivedAfter.archiveThumbnailTransferState)
      assertNotEquals(liveAfter.remoteKey, archivedAfter.remoteKey)

      assertEquals(liveAfter.remoteKey, missingAfter.remoteKey)
      assertEquals(liveAfter.remoteLocation, missingAfter.remoteLocation)
      assertArrayEquals(liveDigest, missingAfter.remoteDigest!!)
      assertEquals(liveAfter.archiveTransferState, missingAfter.archiveTransferState)
    }
  }

  @Test
  fun backfillMissingRemoteKeys_adoptsArchiveOnlyKeyWithoutChangingItsSource() {
    test {
      val archived = insertWithData(DATA_A)
      val missingKey = insertWithData(DATA_A)
      upload(archived)

      val archiveKey = ByteArray(64) { 13 }
      val archiveDigest = byteArrayOf(14, 15, 16)
      SignalDatabase.attachments.writableDatabase.update(AttachmentTable.TABLE_NAME)
        .values(
          AttachmentTable.REMOTE_KEY to Base64.encodeWithPadding(archiveKey),
          AttachmentTable.REMOTE_LOCATION to null,
          AttachmentTable.REMOTE_DIGEST to archiveDigest,
          AttachmentTable.ARCHIVE_TRANSFER_STATE to AttachmentTable.ArchiveTransferState.FINISHED.value,
          AttachmentTable.ARCHIVE_CDN to Cdn.CDN_2.cdnNumber,
          AttachmentTable.ARCHIVE_THUMBNAIL_TRANSFER_STATE to AttachmentTable.ArchiveTransferState.FINISHED.value
        )
        .where("${AttachmentTable.ID} = ?", archived.id)
        .run()

      SignalDatabase.attachments.writableDatabase.update(AttachmentTable.TABLE_NAME)
        .values(
          AttachmentTable.REMOTE_KEY to null,
          AttachmentTable.REMOTE_LOCATION to null,
          AttachmentTable.REMOTE_DIGEST to null,
          AttachmentTable.REMOTE_INCREMENTAL_DIGEST to null,
          AttachmentTable.REMOTE_INCREMENTAL_DIGEST_CHUNK_SIZE to 0,
          AttachmentTable.ARCHIVE_TRANSFER_STATE to AttachmentTable.ArchiveTransferState.NONE.value,
          AttachmentTable.ARCHIVE_CDN to null,
          AttachmentTable.ARCHIVE_THUMBNAIL_TRANSFER_STATE to AttachmentTable.ArchiveTransferState.NONE.value
        )
        .where("${AttachmentTable.ID} = ?", missingKey.id)
        .run()

      val archiveBefore = SignalDatabase.attachments.getAttachment(archived)!!
      BackfillDigestsForDataFileJob(dataFile(archived).absolutePath).run()

      val archiveAfter = SignalDatabase.attachments.getAttachment(archived)!!
      val missingAfter = SignalDatabase.attachments.getAttachment(missingKey)!!
      assertEquals(archiveBefore.remoteKey, archiveAfter.remoteKey)
      assertEquals(archiveBefore.remoteLocation, archiveAfter.remoteLocation)
      assertArrayEquals(archiveBefore.remoteDigest!!, archiveAfter.remoteDigest!!)
      assertArrayEquals(archiveBefore.incrementalDigest!!, archiveAfter.incrementalDigest!!)
      assertEquals(archiveBefore.incrementalMacChunkSize, archiveAfter.incrementalMacChunkSize)
      assertEquals(archiveBefore.cdn, archiveAfter.cdn)
      assertEquals(archiveBefore.uploadTimestamp, archiveAfter.uploadTimestamp)
      assertEquals(archiveBefore.archiveTransferState, archiveAfter.archiveTransferState)
      assertEquals(archiveBefore.archiveCdn, archiveAfter.archiveCdn)
      assertEquals(archiveBefore.archiveThumbnailTransferState, archiveAfter.archiveThumbnailTransferState)
      assertEquals(Base64.encodeWithPadding(archiveKey), missingAfter.remoteKey)
      assertNull(missingAfter.remoteLocation)
      assertNull(missingAfter.remoteDigest)
      assertEquals(AttachmentTable.ArchiveTransferState.NONE, missingAfter.archiveTransferState)
    }
  }

  @Test
  fun backfillMissingRemoteKeys_generatesOneSharedKeyWithoutInventingDigest() {
    test {
      val id1 = insertWithData(DATA_A)
      val id2 = insertWithData(DATA_A)
      assertDataFilesAreTheSame(id1, id2)
      val dataFile = dataFile(id1).absolutePath

      listOf(id1, id2).forEach { id ->
        SignalDatabase.attachments.writableDatabase.update(AttachmentTable.TABLE_NAME)
          .values(
            AttachmentTable.TRANSFER_STATE to AttachmentTable.TRANSFER_PROGRESS_DONE,
            AttachmentTable.REMOTE_KEY to null,
            AttachmentTable.REMOTE_LOCATION to null,
            AttachmentTable.REMOTE_DIGEST to null,
            AttachmentTable.REMOTE_INCREMENTAL_DIGEST to null,
            AttachmentTable.REMOTE_INCREMENTAL_DIGEST_CHUNK_SIZE to 0,
            AttachmentTable.ARCHIVE_TRANSFER_STATE to AttachmentTable.ArchiveTransferState.NONE.value,
            AttachmentTable.ARCHIVE_CDN to null,
            AttachmentTable.ARCHIVE_THUMBNAIL_TRANSFER_STATE to AttachmentTable.ArchiveTransferState.NONE.value
          )
          .where("${AttachmentTable.ID} = ?", id.id)
          .run()
      }

      BackfillDigestsForDataFileJob(dataFile).run()

      val attachment1 = SignalDatabase.attachments.getAttachment(id1)!!
      val attachment2 = SignalDatabase.attachments.getAttachment(id2)!!
      assertNotNull(attachment1.remoteKey)
      assertEquals(attachment1.remoteKey, attachment2.remoteKey)
      assertNull(attachment1.remoteLocation)
      assertNull(attachment2.remoteLocation)
      assertNull(attachment1.remoteDigest)
      assertNull(attachment2.remoteDigest)
    }
  }

  @Test
  fun backfillMissingRemoteKeys_skipsKeylessRowsWithExistingRemoteIdentity() {
    test {
      val id = insertWithData(DATA_A)
      val dataFile = dataFile(id).absolutePath
      val digest = byteArrayOf(9, 8, 7)

      SignalDatabase.attachments.writableDatabase.update(AttachmentTable.TABLE_NAME)
        .values(
          AttachmentTable.TRANSFER_STATE to AttachmentTable.TRANSFER_PROGRESS_DONE,
          AttachmentTable.REMOTE_KEY to null,
          AttachmentTable.REMOTE_LOCATION to "keyless-live-location",
          AttachmentTable.REMOTE_DIGEST to digest,
          AttachmentTable.ARCHIVE_TRANSFER_STATE to AttachmentTable.ArchiveTransferState.FINISHED.value,
          AttachmentTable.ARCHIVE_CDN to Cdn.CDN_3.cdnNumber
        )
        .where("${AttachmentTable.ID} = ?", id.id)
        .run()

      BackfillDigestsForDataFileJob(dataFile).run()

      val after = SignalDatabase.attachments.getAttachment(id)!!
      assertNull(after.remoteKey)
      assertEquals("keyless-live-location", after.remoteLocation)
      assertArrayEquals(digest, after.remoteDigest!!)
      assertEquals(AttachmentTable.ArchiveTransferState.FINISHED, after.archiveTransferState)
      assertEquals(Cdn.CDN_3.cdnNumber, after.archiveCdn)
    }
  }

  @Test
  fun backfillMissingRemoteKeys_preservesTargetThumbnailWhenDonorHasNone() {
    test {
      val donor = insertWithData(DATA_A)
      val target = insertWithData(DATA_A)
      upload(donor)
      assertDataFilesAreTheSame(donor, target)

      val targetOnlyKey = ByteArray(64) { 21 }
      SignalDatabase.attachments.writableDatabase.update(AttachmentTable.TABLE_NAME)
        .values(
          AttachmentTable.REMOTE_KEY to Base64.encodeWithPadding(targetOnlyKey),
          AttachmentTable.REMOTE_LOCATION to null,
          AttachmentTable.REMOTE_DIGEST to null,
          AttachmentTable.REMOTE_INCREMENTAL_DIGEST to null,
          AttachmentTable.REMOTE_INCREMENTAL_DIGEST_CHUNK_SIZE to 0,
          AttachmentTable.ARCHIVE_TRANSFER_STATE to AttachmentTable.ArchiveTransferState.NONE.value,
          AttachmentTable.ARCHIVE_CDN to null,
          AttachmentTable.ARCHIVE_THUMBNAIL_TRANSFER_STATE to AttachmentTable.ArchiveTransferState.NONE.value,
          AttachmentTable.THUMBNAIL_FILE to null,
          AttachmentTable.THUMBNAIL_RANDOM to null,
          AttachmentTable.THUMBNAIL_RESTORE_STATE to AttachmentTable.ThumbnailRestoreState.NONE.value
        )
        .where("${AttachmentTable.ID} = ?", target.id)
        .run()

      val targetBeforeThumbnail = SignalDatabase.attachments.getAttachment(target)!!
      assertNotNull(targetBeforeThumbnail.dataHash)
      assertNotNull(targetBeforeThumbnail.remoteKey)
      SignalDatabase.attachments.finalizeAttachmentThumbnailAfterUpload(
        attachmentId = target,
        attachmentPlaintextHash = targetBeforeThumbnail.dataHash!!,
        attachmentRemoteKey = targetBeforeThumbnail.remoteKey!!,
        data = DATA_A
      )

      SignalDatabase.attachments.writableDatabase.update(AttachmentTable.TABLE_NAME)
        .values(
          AttachmentTable.THUMBNAIL_FILE to null,
          AttachmentTable.THUMBNAIL_RANDOM to null,
          AttachmentTable.THUMBNAIL_RESTORE_STATE to AttachmentTable.ThumbnailRestoreState.NONE.value
        )
        .where("${AttachmentTable.ID} = ?", donor.id)
        .run()

      val donorBefore = SignalDatabase.attachments.getDataFileInfo(donor)!!
      val targetBefore = SignalDatabase.attachments.getDataFileInfo(target)!!
      assertNull(donorBefore.thumbnailFile)
      assertNull(donorBefore.thumbnailRandom)
      assertNotNull(targetBefore.thumbnailFile)
      assertNotNull(targetBefore.thumbnailRandom)
      assertTrue(File(targetBefore.thumbnailFile!!).exists())

      SignalDatabase.attachments.writableDatabase.update(AttachmentTable.TABLE_NAME)
        .values(
          AttachmentTable.REMOTE_KEY to null,
          AttachmentTable.REMOTE_LOCATION to null,
          AttachmentTable.REMOTE_DIGEST to null,
          AttachmentTable.REMOTE_INCREMENTAL_DIGEST to null,
          AttachmentTable.REMOTE_INCREMENTAL_DIGEST_CHUNK_SIZE to 0,
          AttachmentTable.ARCHIVE_TRANSFER_STATE to AttachmentTable.ArchiveTransferState.NONE.value,
          AttachmentTable.ARCHIVE_CDN to null,
          AttachmentTable.ARCHIVE_THUMBNAIL_TRANSFER_STATE to AttachmentTable.ArchiveTransferState.NONE.value
        )
        .where("${AttachmentTable.ID} = ?", target.id)
        .run()

      BackfillDigestsForDataFileJob(dataFile(donor).absolutePath).run()

      val donorAfter = SignalDatabase.attachments.getAttachment(donor)!!
      val targetAfter = SignalDatabase.attachments.getAttachment(target)!!
      val targetThumbnailAfter = SignalDatabase.attachments.getDataFileInfo(target)!!
      assertEquals(donorAfter.remoteKey, targetAfter.remoteKey)
      assertEquals(donorAfter.remoteLocation, targetAfter.remoteLocation)
      assertArrayEquals(donorAfter.remoteDigest!!, targetAfter.remoteDigest!!)
      assertEquals(targetBefore.thumbnailFile, targetThumbnailAfter.thumbnailFile)
      assertArrayEquals(targetBefore.thumbnailRandom!!, targetThumbnailAfter.thumbnailRandom!!)
      assertEquals(targetBefore.thumbnailRestoreState, targetThumbnailAfter.thumbnailRestoreState)
    }
  }

  @Test
  fun createRemoteKeyIfNecessary_preservesTargetThumbnailWhenDonorHasNone() {
    test {
      val donor = insertWithData(DATA_A)
      val target = insertWithData(DATA_A)
      val targetThumbnailBefore = prepareKeylessTargetWithThumbnail(donor, target)

      SignalDatabase.attachments.createRemoteKeyIfNecessary(target)

      val donorAfter = SignalDatabase.attachments.getAttachment(donor)!!
      val targetAfter = SignalDatabase.attachments.getAttachment(target)!!
      val targetThumbnailAfter = SignalDatabase.attachments.getDataFileInfo(target)!!
      assertNull(SignalDatabase.attachments.getDataFileInfo(donor)!!.thumbnailFile)
      assertEquals(donorAfter.remoteKey, targetAfter.remoteKey)
      assertEquals(donorAfter.remoteLocation, targetAfter.remoteLocation)
      assertArrayEquals(donorAfter.remoteDigest!!, targetAfter.remoteDigest!!)
      assertEquals(targetThumbnailBefore.thumbnailFile, targetThumbnailAfter.thumbnailFile)
      assertArrayEquals(targetThumbnailBefore.thumbnailRandom!!, targetThumbnailAfter.thumbnailRandom!!)
      assertEquals(targetThumbnailBefore.thumbnailRestoreState, targetThumbnailAfter.thumbnailRestoreState)
    }
  }

  @Test
  fun createRemoteKeyIfNecessary_copiesDonorThumbnailToEmptyTarget() {
    test {
      val donor = insertWithData(DATA_A)
      val target = insertWithData(DATA_A)
      val donorThumbnailBefore = prepareKeylessTargetWithoutThumbnailWithDonorThumbnail(donor, target)

      SignalDatabase.attachments.createRemoteKeyIfNecessary(target)

      val donorAfter = SignalDatabase.attachments.getAttachment(donor)!!
      val targetAfter = SignalDatabase.attachments.getAttachment(target)!!
      val targetThumbnailAfter = SignalDatabase.attachments.getDataFileInfo(target)!!
      assertEquals(donorAfter.remoteKey, targetAfter.remoteKey)
      assertEquals(donorAfter.remoteLocation, targetAfter.remoteLocation)
      assertArrayEquals(donorAfter.remoteDigest!!, targetAfter.remoteDigest!!)
      assertEquals(donorThumbnailBefore.thumbnailFile, targetThumbnailAfter.thumbnailFile)
      assertArrayEquals(donorThumbnailBefore.thumbnailRandom!!, targetThumbnailAfter.thumbnailRandom!!)
      assertEquals(donorThumbnailBefore.thumbnailRestoreState, targetThumbnailAfter.thumbnailRestoreState)
    }
  }

  @Test
  fun createRemoteKeyForAttachmentsThatNeedArchiveUpload_preservesTargetThumbnailWhenDonorHasNone() {
    test {
      val donor = insertWithData(DATA_A)
      val target = insertWithData(DATA_A)
      val targetThumbnailBefore = prepareKeylessTargetWithThumbnail(donor, target)

      SignalDatabase.attachments.createRemoteKeyForAttachmentsThatNeedArchiveUpload()

      val donorAfter = SignalDatabase.attachments.getAttachment(donor)!!
      val targetAfter = SignalDatabase.attachments.getAttachment(target)!!
      val targetThumbnailAfter = SignalDatabase.attachments.getDataFileInfo(target)!!
      assertNull(SignalDatabase.attachments.getDataFileInfo(donor)!!.thumbnailFile)
      assertEquals(donorAfter.remoteKey, targetAfter.remoteKey)
      assertEquals(donorAfter.remoteLocation, targetAfter.remoteLocation)
      assertArrayEquals(donorAfter.remoteDigest!!, targetAfter.remoteDigest!!)
      assertEquals(targetThumbnailBefore.thumbnailFile, targetThumbnailAfter.thumbnailFile)
      assertArrayEquals(targetThumbnailBefore.thumbnailRandom!!, targetThumbnailAfter.thumbnailRandom!!)
      assertEquals(targetThumbnailBefore.thumbnailRestoreState, targetThumbnailAfter.thumbnailRestoreState)
    }
  }

  @Test
  fun createRemoteKeyForAttachmentsThatNeedArchiveUpload_copiesDonorThumbnailToEmptyTarget() {
    test {
      val donor = insertWithData(DATA_A)
      val target = insertWithData(DATA_A)
      val donorThumbnailBefore = prepareKeylessTargetWithoutThumbnailWithDonorThumbnail(donor, target)

      SignalDatabase.attachments.createRemoteKeyForAttachmentsThatNeedArchiveUpload()

      val donorAfter = SignalDatabase.attachments.getAttachment(donor)!!
      val targetAfter = SignalDatabase.attachments.getAttachment(target)!!
      val targetThumbnailAfter = SignalDatabase.attachments.getDataFileInfo(target)!!
      assertEquals(donorAfter.remoteKey, targetAfter.remoteKey)
      assertEquals(donorAfter.remoteLocation, targetAfter.remoteLocation)
      assertArrayEquals(donorAfter.remoteDigest!!, targetAfter.remoteDigest!!)
      assertEquals(donorThumbnailBefore.thumbnailFile, targetThumbnailAfter.thumbnailFile)
      assertArrayEquals(donorThumbnailBefore.thumbnailRandom!!, targetThumbnailAfter.thumbnailRandom!!)
      assertEquals(donorThumbnailBefore.thumbnailRestoreState, targetThumbnailAfter.thumbnailRestoreState)
    }
  }

  @Test
  fun migration() {
    // Verifying that getUnhashedDataFile only returns if there's actually missing hashes
    test {
      val id = insertWithData(DATA_A)
      upload(id)
      assertNull(SignalDatabase.attachments.getUnhashedDataFile())
    }

    // Verifying that getUnhashedDataFile finds the missing hash
    test {
      val id = insertWithData(DATA_A)
      upload(id)
      clearHashes(id)
      assertNotNull(SignalDatabase.attachments.getUnhashedDataFile())
    }

    // Verifying that getUnhashedDataFile doesn't return if the file isn't done downloading
    test {
      val id = insertWithData(DATA_A)
      upload(id)
      setTransferState(id, AttachmentTable.TRANSFER_PROGRESS_PENDING)
      clearHashes(id)
      assertNull(SignalDatabase.attachments.getUnhashedDataFile())
    }

    // If two attachments share the same file, when we backfill the hash, make sure both get their hashes set
    test {
      val id1 = insertWithData(DATA_A)
      val id2 = insertWithData(DATA_A)
      upload(id1)
      upload(id2)

      clearHashes(id1)
      clearHashes(id2)

      val file = dataFile(id1)
      SignalDatabase.attachments.setHashForDataFile(file, DATA_A_HASH)

      assertDataHashEnd(id1, DATA_A_HASH)
      assertDataHashEndMatches(id1, id2)
    }

    // Creates a situation where two different attachments have the same data but wrote to different files, and verifies the migration dedupes it
    test {
      val id1 = insertWithData(DATA_A)
      upload(id1)
      clearHashes(id1)

      val id2 = insertWithData(DATA_A)
      upload(id2)
      clearHashes(id2)

      assertDataFilesAreDifferent(id1, id2)

      val file1 = dataFile(id1)
      SignalDatabase.attachments.setHashForDataFile(file1, DATA_A_HASH)

      assertDataHashEnd(id1, DATA_A_HASH)
      assertDataFilesAreDifferent(id1, id2)

      val file2 = dataFile(id2)
      SignalDatabase.attachments.setHashForDataFile(file2, DATA_A_HASH)

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashEndMatches(id1, id2)
      assertFalse(file2.exists())
    }

    // We've got three files now with the same data, with two of them sharing a file. We want to make sure *both* entries that share the same file get deduped.
    test {
      val id1 = insertWithData(DATA_A)
      upload(id1)
      clearHashes(id1)

      val id2 = insertWithData(DATA_A)
      val id3 = insertWithData(DATA_A)
      upload(id2)
      upload(id3)
      clearHashes(id2)
      clearHashes(id3)

      assertDataFilesAreDifferent(id1, id2)
      assertDataFilesAreTheSame(id2, id3)

      val file1 = dataFile(id1)
      SignalDatabase.attachments.setHashForDataFile(file1, DATA_A_HASH)
      assertDataHashEnd(id1, DATA_A_HASH)

      val file2 = dataFile(id2)
      SignalDatabase.attachments.setHashForDataFile(file2, DATA_A_HASH)

      assertDataFilesAreTheSame(id1, id2)
      assertDataHashEndMatches(id1, id2)
      assertDataHashEndMatches(id2, id3)
      assertFalse(file2.exists())
    }

    // We don't want to mess with files that are still downloading, so this makes sure that even if data matches, we don't dedupe and don't delete the file
    test {
      val id1 = insertWithData(DATA_A)
      upload(id1)
      clearHashes(id1)

      val id2 = insertWithData(DATA_A)
      // *not* uploaded
      clearHashes(id2)

      assertDataFilesAreDifferent(id1, id2)

      val file1 = dataFile(id1)
      SignalDatabase.attachments.setHashForDataFile(file1, DATA_A_HASH)
      assertDataHashEnd(id1, DATA_A_HASH)

      val file2 = dataFile(id2)
      SignalDatabase.attachments.setHashForDataFile(file2, DATA_A_HASH)

      assertDataFilesAreDifferent(id1, id2)
      assertTrue(file2.exists())
    }
  }

  private class TestContext {
    fun insertUndownloadedPlaceholder(): AttachmentId {
      return SignalDatabase.attachments.insertAttachmentsForMessage(
        mmsId = 1,
        attachments = listOf(
          PointerAttachment(
            contentType = "image/jpeg",
            transferState = AttachmentTable.TRANSFER_PROGRESS_PENDING,
            size = 100,
            fileName = null,
            cdn = Cdn.CDN_3,
            location = "somelocation",
            key = Base64.encodeWithPadding(Util.getSecretBytes(64)),
            iv = null,
            digest = Util.getSecretBytes(64),
            incrementalDigest = null,
            incrementalMacChunkSize = 0,
            fastPreflightId = null,
            voiceNote = false,
            borderless = false,
            videoGif = false,
            width = 100,
            height = 100,
            uploadTimestamp = System.currentTimeMillis(),
            caption = null,
            stickerLocator = null,
            blurHash = null,
            uuid = UUID.randomUUID(),
            quote = false,
            quoteTargetContentType = null
          )
        ),
        quoteAttachment = emptyList()
      ).values.first()
    }

    fun insertWithData(data: ByteArray, transformProperties: TransformProperties = TransformProperties.empty()): AttachmentId {
      val uri = AppDependencies.blobs.forData(data).createForSingleSessionInMemory()

      val attachment = UriAttachmentBuilder.build(
        id = Random.nextLong(),
        uri = uri,
        contentType = MediaUtil.IMAGE_JPEG,
        transformProperties = transformProperties
      )

      return SignalDatabase.attachments.insertAttachmentForPreUpload(attachment).attachmentId
    }

    fun insertQuote(attachmentId: AttachmentId): AttachmentId {
      val originalAttachment = SignalDatabase.attachments.getAttachment(attachmentId)!!
      val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.self())
      val messageId = SignalDatabase.messages.insertMessageOutbox(
        message = OutgoingMessage(
          threadRecipient = Recipient.self(),
          sentTimeMillis = System.currentTimeMillis(),
          body = "some text",
          outgoingQuote = QuoteModel(
            id = 123,
            author = Recipient.self().id,
            text = "Some quote text",
            missingState = QuoteMissingState.None,
            attachment = originalAttachment,
            mentions = emptyList(),
            type = QuoteModel.Type.NORMAL,
            bodyRanges = null
          )
        ),
        threadId = threadId,
        forceSms = false,
        insertListener = null
      ).messageId

      val attachments = SignalDatabase.attachments.getAttachmentsForMessage(messageId)
      return attachments[0].attachmentId
    }

    fun compress(attachmentId: AttachmentId, newData: ByteArray, mp4FastStart: Boolean = false) {
      val databaseAttachment = SignalDatabase.attachments.getAttachment(attachmentId)!!
      SignalDatabase.attachments.updateAttachmentData(databaseAttachment, newData.asMediaStream())
      SignalDatabase.attachments.markAttachmentAsTransformed(attachmentId, withFastStart = mp4FastStart)
    }

    fun upload(attachmentId: AttachmentId, uploadTimestamp: Long = System.currentTimeMillis()) {
      SignalDatabase.attachments.createRemoteKeyIfNecessary(attachmentId)
      SignalDatabase.attachments.finalizeAttachmentAfterUpload(attachmentId, AttachmentTableTestUtil.createUploadResult(attachmentId, uploadTimestamp))

      val attachment = SignalDatabase.attachments.getAttachment(attachmentId)!!
      SignalDatabase.attachments.setArchiveCdn(
        attachmentId = attachmentId,
        archiveCdn = Cdn.CDN_3.cdnNumber
      )
    }

    fun prepareKeylessTargetWithThumbnail(donor: AttachmentId, target: AttachmentId): AttachmentTable.DataFileInfo {
      upload(donor)
      assertDataFilesAreTheSame(donor, target)

      val targetOnlyKey = ByteArray(64) { 21 }
      SignalDatabase.attachments.writableDatabase.update(AttachmentTable.TABLE_NAME)
        .values(
          AttachmentTable.REMOTE_KEY to Base64.encodeWithPadding(targetOnlyKey),
          AttachmentTable.THUMBNAIL_FILE to null,
          AttachmentTable.THUMBNAIL_RANDOM to null,
          AttachmentTable.THUMBNAIL_RESTORE_STATE to AttachmentTable.ThumbnailRestoreState.NONE.value
        )
        .where("${AttachmentTable.ID} = ?", target.id)
        .run()

      val targetBeforeThumbnail = SignalDatabase.attachments.getAttachment(target)!!
      SignalDatabase.attachments.finalizeAttachmentThumbnailAfterUpload(
        attachmentId = target,
        attachmentPlaintextHash = targetBeforeThumbnail.dataHash!!,
        attachmentRemoteKey = targetBeforeThumbnail.remoteKey!!,
        data = DATA_A
      )

      SignalDatabase.attachments.writableDatabase.update(AttachmentTable.TABLE_NAME)
        .values(
          AttachmentTable.THUMBNAIL_FILE to null,
          AttachmentTable.THUMBNAIL_RANDOM to null,
          AttachmentTable.THUMBNAIL_RESTORE_STATE to AttachmentTable.ThumbnailRestoreState.NONE.value
        )
        .where("${AttachmentTable.ID} = ?", donor.id)
        .run()

      val targetThumbnailBefore = SignalDatabase.attachments.getDataFileInfo(target)!!
      assertNotNull(targetThumbnailBefore.thumbnailFile)
      assertNotNull(targetThumbnailBefore.thumbnailRandom)
      assertTrue(File(targetThumbnailBefore.thumbnailFile!!).exists())
      clearRemoteIdentity(target)
      return targetThumbnailBefore
    }

    fun prepareKeylessTargetWithoutThumbnailWithDonorThumbnail(donor: AttachmentId, target: AttachmentId): AttachmentTable.DataFileInfo {
      upload(donor)
      assertDataFilesAreTheSame(donor, target)

      val donorBeforeThumbnail = SignalDatabase.attachments.getAttachment(donor)!!
      SignalDatabase.attachments.finalizeAttachmentThumbnailAfterUpload(
        attachmentId = donor,
        attachmentPlaintextHash = donorBeforeThumbnail.dataHash!!,
        attachmentRemoteKey = donorBeforeThumbnail.remoteKey!!,
        data = DATA_A
      )

      SignalDatabase.attachments.writableDatabase.update(AttachmentTable.TABLE_NAME)
        .values(
          AttachmentTable.THUMBNAIL_FILE to null,
          AttachmentTable.THUMBNAIL_RANDOM to null,
          AttachmentTable.THUMBNAIL_RESTORE_STATE to AttachmentTable.ThumbnailRestoreState.NONE.value
        )
        .where("${AttachmentTable.ID} = ?", target.id)
        .run()

      val donorThumbnailBefore = SignalDatabase.attachments.getDataFileInfo(donor)!!
      assertNotNull(donorThumbnailBefore.thumbnailFile)
      assertNotNull(donorThumbnailBefore.thumbnailRandom)
      assertTrue(File(donorThumbnailBefore.thumbnailFile!!).exists())
      clearRemoteIdentity(target)
      return donorThumbnailBefore
    }

    private fun clearRemoteIdentity(attachmentId: AttachmentId) {
      SignalDatabase.attachments.writableDatabase.update(AttachmentTable.TABLE_NAME)
        .values(
          AttachmentTable.REMOTE_KEY to null,
          AttachmentTable.REMOTE_LOCATION to null,
          AttachmentTable.REMOTE_DIGEST to null,
          AttachmentTable.REMOTE_INCREMENTAL_DIGEST to null,
          AttachmentTable.REMOTE_INCREMENTAL_DIGEST_CHUNK_SIZE to 0,
          AttachmentTable.UPLOAD_TIMESTAMP to 0,
          AttachmentTable.ARCHIVE_TRANSFER_STATE to AttachmentTable.ArchiveTransferState.NONE.value,
          AttachmentTable.ARCHIVE_CDN to null,
          AttachmentTable.ARCHIVE_THUMBNAIL_TRANSFER_STATE to AttachmentTable.ArchiveTransferState.NONE.value
        )
        .where("${AttachmentTable.ID} = ?", attachmentId.id)
        .run()
    }

    fun download(attachmentId: AttachmentId, data: ByteArray, properPadding: Boolean = true) {
      val paddedData = if (properPadding) {
        PaddingInputStream(data.inputStream(), data.size.toLong()).readFully()
      } else {
        val badPadding = ByteArray(16) { 42 }
        data + badPadding
      }

      SignalDatabase.attachments.finalizeAttachmentAfterDownload(
        mmsId = 1,
        attachmentId = attachmentId,
        inputStream = LimitedInputStream(paddedData.inputStream(), data.size.toLong())
      )
    }

    fun delete(attachmentId: AttachmentId) {
      SignalDatabase.attachments.deleteAttachment(attachmentId)
    }

    fun dataFile(attachmentId: AttachmentId): File {
      return SignalDatabase.attachments.getDataFileInfo(attachmentId)!!.file
    }

    fun setTransferState(attachmentId: AttachmentId, transferState: Int) {
      // messageId doesn't actually matter -- that's for notifying listeners
      SignalDatabase.attachments.setTransferState(messageId = -1, attachmentId = attachmentId, transferState = transferState)
    }

    fun clearHashes(id: AttachmentId) {
      SignalDatabase.attachments.writableDatabase
        .update(AttachmentTable.TABLE_NAME)
        .values(
          AttachmentTable.DATA_HASH_START to null,
          AttachmentTable.DATA_HASH_END to null
        )
        .where("${AttachmentTable.ID} = ?", id)
        .run()
    }

    fun assertDeleted(attachmentId: AttachmentId) {
      assertNull("$attachmentId exists, but it shouldn't!", SignalDatabase.attachments.getAttachment(attachmentId))
    }

    fun assertRowAndFileExists(attachmentId: AttachmentId) {
      val databaseAttachment = SignalDatabase.attachments.getAttachment(attachmentId)
      assertNotNull("$attachmentId does not exist!", databaseAttachment)

      val dataFileInfo = SignalDatabase.attachments.getDataFileInfo(attachmentId)
      assertTrue("The file for $attachmentId does not exist!", dataFileInfo!!.file.exists())
    }

    fun assertRowExists(attachmentId: AttachmentId) {
      val databaseAttachment = SignalDatabase.attachments.getAttachment(attachmentId)
      assertNotNull("$attachmentId does not exist!", databaseAttachment)
    }

    fun assertDataFilesAreTheSame(lhs: AttachmentId, rhs: AttachmentId) {
      val lhsInfo = SignalDatabase.attachments.getDataFileInfo(lhs)!!
      val rhsInfo = SignalDatabase.attachments.getDataFileInfo(rhs)!!

      assert(lhsInfo.file.exists())
      assert(rhsInfo.file.exists())

      assertEquals(lhsInfo.file, rhsInfo.file)
      assertEquals(lhsInfo.length, rhsInfo.length)
      assertArrayEquals(lhsInfo.random, rhsInfo.random)
    }

    fun assertDataFilesAreDifferent(lhs: AttachmentId, rhs: AttachmentId) {
      val lhsInfo = SignalDatabase.attachments.getDataFileInfo(lhs)!!
      val rhsInfo = SignalDatabase.attachments.getDataFileInfo(rhs)!!

      assert(lhsInfo.file.exists())
      assert(rhsInfo.file.exists())

      assertNotEquals(lhsInfo.file, rhsInfo.file)
    }

    fun assertDataHashStartMatches(lhs: AttachmentId, rhs: AttachmentId) {
      val lhsInfo = SignalDatabase.attachments.getDataFileInfo(lhs)!!
      val rhsInfo = SignalDatabase.attachments.getDataFileInfo(rhs)!!

      assertNotNull(lhsInfo.hashStart)
      assertEquals("DATA_HASH_START's did not match!", lhsInfo.hashStart, rhsInfo.hashStart)
    }

    fun assertDataHashEndMatches(lhs: AttachmentId, rhs: AttachmentId) {
      val lhsInfo = SignalDatabase.attachments.getDataFileInfo(lhs)!!
      val rhsInfo = SignalDatabase.attachments.getDataFileInfo(rhs)!!

      assertNotNull(lhsInfo.hashEnd)
      assertEquals("DATA_HASH_END's did not match!", lhsInfo.hashEnd, rhsInfo.hashEnd)
    }

    fun assertDataHashEnd(id: AttachmentId, byteArray: ByteArray) {
      val dataFileInfo = SignalDatabase.attachments.getDataFileInfo(id)!!
      assertArrayEquals(byteArray, Base64.decode(dataFileInfo.hashEnd!!))
    }

    fun assertRemoteFieldsMatch(lhs: AttachmentId, rhs: AttachmentId) {
      val lhsAttachment = SignalDatabase.attachments.getAttachment(lhs)!!
      val rhsAttachment = SignalDatabase.attachments.getAttachment(rhs)!!

      assertEquals(lhsAttachment.remoteLocation, rhsAttachment.remoteLocation)
      assertEquals(lhsAttachment.remoteKey, rhsAttachment.remoteKey)
      assertArrayEquals(lhsAttachment.remoteDigest, rhsAttachment.remoteDigest)
      assertArrayEquals(lhsAttachment.incrementalDigest, rhsAttachment.incrementalDigest)
      assertEquals(lhsAttachment.incrementalMacChunkSize, rhsAttachment.incrementalMacChunkSize)
      assertEquals(lhsAttachment.cdn.cdnNumber, rhsAttachment.cdn.cdnNumber)
    }

    fun assertArchiveFieldsMatch(lhs: AttachmentId, rhs: AttachmentId) {
      val lhsAttachment = SignalDatabase.attachments.getAttachment(lhs)!!
      val rhsAttachment = SignalDatabase.attachments.getAttachment(rhs)!!

      assertEquals(lhsAttachment.archiveCdn, rhsAttachment.archiveCdn)
    }

    fun assertDoesNotHaveRemoteFields(attachmentId: AttachmentId) {
      val databaseAttachment = SignalDatabase.attachments.getAttachment(attachmentId)!!
      assertEquals(0, databaseAttachment.uploadTimestamp)
      assertNull(databaseAttachment.remoteLocation)
      assertNull(databaseAttachment.remoteDigest)
      assertNull(databaseAttachment.remoteKey)
      assertEquals(0, databaseAttachment.cdn.cdnNumber)
    }

    fun assertSkipTransform(attachmentId: AttachmentId, state: Boolean) {
      val transformProperties = SignalDatabase.attachments.getTransformProperties(attachmentId)!!
      assertEquals("Incorrect skipTransform!", transformProperties.skipTransform, state)
    }

    private fun ByteArray.asMediaStream(): MediaStream {
      return MediaStream(this.inputStream(), MediaUtil.IMAGE_JPEG, 2, 2)
    }
  }

  private fun test(content: TestContext.() -> Unit) {
    SignalDatabase.attachments.deleteAllAttachments()
    val context = TestContext()
    context.content()
  }
}
