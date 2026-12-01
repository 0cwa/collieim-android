/*
 * Copyright 2026 Collie Messenger
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.remoteconfig.RemoteConfig

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ExternalChatGalleryContractTest {

  private val context: Application = ApplicationProvider.getApplicationContext()

  @Before
  fun setUp() {
    mockkObject(RemoteConfig)
    every { RemoteConfig.maxAttachmentCount } returns 2
  }

  @After
  fun tearDown() {
    unmockkObject(RemoteConfig)
  }

  @Test
  fun `document picker requests multiple images and videos with persistable read access`() {
    val intent = ConversationActivityResultContracts.SystemMediaPicker.createIntent(
      context,
      ConversationActivityResultContracts.SystemMediaPicker.Mode.DOCUMENT
    )

    assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
    assertEquals("*/*", intent.type)
    assertEquals(listOf("image/*", "video/*"), intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toList())
    assertEquals(true, intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
    assertEquals(true, intent.hasCategory(Intent.CATEGORY_OPENABLE))
    assertEquals(
      Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
      intent.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
    )
  }

  @Test
  fun `picker result keeps clip order and applies the configured selection limit`() {
    val first = Uri.parse("content://gallery/first")
    val second = Uri.parse("content://gallery/second")
    val third = Uri.parse("content://gallery/third")
    val intent = Intent().apply {
      clipData = ClipData.newUri(context.contentResolver, "selected", first).apply {
        addItem(ClipData.Item(second))
        addItem(ClipData.Item(third))
      }
    }

    assertEquals(
      listOf(first, second),
      ConversationActivityResultContracts.SystemMediaPicker.parseResult(Activity.RESULT_OK, intent)
    )
  }

  @Test
  fun `single selection and cancellation are handled`() {
    val selected = Uri.parse("content://gallery/single")

    assertEquals(
      listOf(selected),
      ConversationActivityResultContracts.SystemMediaPicker.parseResult(Activity.RESULT_OK, Intent().setData(selected))
    )
    assertEquals(emptyList<Uri>(), ConversationActivityResultContracts.SystemMediaPicker.parseResult(0, Intent().setData(selected)))
  }

  @Test
  fun `content picker fallback uses get content with multiple selection`() {
    val intent = ConversationActivityResultContracts.SystemMediaPicker.createIntent(
      context,
      ConversationActivityResultContracts.SystemMediaPicker.Mode.CONTENT
    )

    assertEquals(Intent.ACTION_GET_CONTENT, intent.action)
    assertEquals(true, intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
    assertEquals(false, intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0)
  }
}
