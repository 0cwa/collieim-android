/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.mediaoverview

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.thoughtcrime.securesms.database.AttachmentTable
import org.thoughtcrime.securesms.database.MmsHelper
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.UriAttachmentBuilder
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.testing.SignalActivityRule

@RunWith(AndroidJUnit4::class)
class StorageShareFixtureTest {
  @get:Rule val harness = SignalActivityRule(othersCount = 0, networkEnabled = false)

  @Test
  fun ordinaryStoredImagesAreEligibleForSharing() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val retainFixture = InstrumentationRegistry.getArguments().getString("storageShareCapture") == "true"
    val files = listOf("sample_image.png", "theme_sample.png")
    val attachments = files.mapIndexed { index, name ->
      val bytes = instrumentation.context.assets.open("images/$name").use { it.readBytes() }
      val uri = AppDependencies.blobs.forData(bytes).withMimeType("image/png").createForSingleSessionInMemory()
      UriAttachmentBuilder.build(
        id = index.toLong(),
        uri = uri,
        contentType = "image/png",
        transferState = AttachmentTable.TRANSFER_PROGRESS_DONE,
        size = bytes.size.toLong(),
        fileName = name
      )
    }
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(harness.self)
    val messageId = MmsHelper.insert(
      OutgoingMessage(
        threadRecipient = harness.self,
        sentTimeMillis = System.currentTimeMillis(),
        body = "Offline storage sharing fixture",
        isSecure = true,
        attachments = attachments
      ),
      threadId
    )
    try {
      SignalDatabase.messages.markAsSent(messageId, true)
      val ids = SignalDatabase.attachments.getAttachmentsForMessage(messageId).map { it.attachmentId }
      val stored = SignalDatabase.media.getMediaRecords(ids, emptyList())
      val shareable = MediaActions.getShareableMedia(stored)
      assertEquals(files.toSet(), shareable.map { it.fileName }.toSet())
    } finally {
      if (!retainFixture) SignalDatabase.messages.deleteMessage(messageId)
    }
  }
}
