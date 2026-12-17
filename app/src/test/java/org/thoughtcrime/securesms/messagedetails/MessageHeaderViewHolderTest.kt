/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messagedetails

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEmpty
import assertk.assertions.isTrue
import com.bumptech.glide.RequestManager
import io.mockk.mockk
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.conversation.colors.Colorizer
import org.thoughtcrime.securesms.database.FakeMessageRecords
import org.thoughtcrime.securesms.database.model.MessageSourceKind

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MessageHeaderViewHolderTest {

  private lateinit var themedContext: Context
  private lateinit var itemView: View
  private lateinit var holder: MessageHeaderViewHolder
  private lateinit var sendingDeviceContainer: View
  private lateinit var sendingDevice: TextView
  private lateinit var sendingDeviceCopy: ImageButton
  private lateinit var clipboardManager: ClipboardManager

  @Before
  fun setUp() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    themedContext = ContextThemeWrapper(app, R.style.Theme_Signal_DayNight_NoActionBar)
    itemView = LayoutInflater.from(themedContext).inflate(R.layout.message_details_header, null, false)
    holder = MessageHeaderViewHolder(
      itemView,
      mockk<RequestManager>(relaxed = true),
      mockk<Colorizer>(relaxed = true),
      mockk<MessageDetailsAdapter.Callbacks>(relaxed = true)
    )
    sendingDeviceContainer = itemView.findViewById(R.id.message_details_header_sending_device_container)
    sendingDevice = itemView.findViewById(R.id.message_details_header_sending_device)
    sendingDeviceCopy = itemView.findViewById(R.id.message_details_header_sending_device_copy)
    clipboardManager = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboardManager.setPrimaryClip(ClipData.newPlainText("seed", "initial"))
  }

  @Test
  fun primaryVerifiedDeviceShowsFormattedLabelItalicOnlyAndCopiesNumericId() {
    val record = FakeMessageRecords.buildMediaMmsMessageRecord(
      recipientDeviceId = 99,
      sourceKind = MessageSourceKind.INCOMING_CIPHER,
      sourceDeviceId = 1
    )

    holder.bindSendingDevice(record)

    assertThat(sendingDeviceContainer.visibility).isEqualTo(View.VISIBLE)
    assertThat(sendingDevice.visibility).isEqualTo(View.VISIBLE)
    assertThat(sendingDeviceCopy.visibility).isEqualTo(View.VISIBLE)
    assertThat(sendingDeviceCopy.contentDescription.toString()).isEqualTo("Copy sending device ID")
    assertThat(sendingDevice.text.toString()).isEqualTo("Sending device ID Primary device (1)")

    assertOnlyLabelItalicized(sendingDevice.text as Spanned, "Sending device ID")

    sendingDeviceCopy.performClick()
    assertThat(clipboardText()).isEqualTo("1")

    clipboardManager.setPrimaryClip(ClipData.newPlainText("seed", "cleared"))
    assertThat(sendingDevice.performLongClick()).isTrue()
    assertThat(clipboardText()).isEqualTo("1")
  }

  @Test
  fun linkedVerifiedDeviceShowsLinkedLabelAndCopiesNumericId() {
    val record = FakeMessageRecords.buildMediaMmsMessageRecord(
      recipientDeviceId = 1,
      sourceKind = MessageSourceKind.SYNCED_SENT_TRANSCRIPT,
      sourceDeviceId = 7
    )

    holder.bindSendingDevice(record)

    assertThat(sendingDeviceContainer.visibility).isEqualTo(View.VISIBLE)
    assertThat(sendingDevice.visibility).isEqualTo(View.VISIBLE)
    assertThat(sendingDeviceCopy.visibility).isEqualTo(View.VISIBLE)
    assertThat(sendingDevice.text.toString()).isEqualTo("Sending device ID Linked device (7)")

    assertOnlyLabelItalicized(sendingDevice.text as Spanned, "Sending device ID")

    sendingDeviceCopy.performClick()
    assertThat(clipboardText()).isEqualTo("7")

    clipboardManager.setPrimaryClip(ClipData.newPlainText("seed", "cleared"))
    assertThat(sendingDevice.performLongClick()).isTrue()
    assertThat(clipboardText()).isEqualTo("7")
  }

  @Test
  fun unknownOrMissingSourceDeviceRemainsHiddenEvenWhenLegacyFromDeviceIdIsSet() {
    val unknownRecord = FakeMessageRecords.buildMediaMmsMessageRecord(
      recipientDeviceId = 4,
      sourceKind = MessageSourceKind.UNKNOWN,
      sourceDeviceId = 4
    )

    holder.bindSendingDevice(unknownRecord)

    assertThat(sendingDeviceContainer.visibility).isEqualTo(View.GONE)
    assertThat(sendingDevice.visibility).isEqualTo(View.GONE)
    assertThat(sendingDeviceCopy.visibility).isEqualTo(View.GONE)

    val nullIdRecord = FakeMessageRecords.buildMediaMmsMessageRecord(
      recipientDeviceId = 4,
      sourceKind = MessageSourceKind.INCOMING_CIPHER,
      sourceDeviceId = null
    )

    holder.bindSendingDevice(nullIdRecord)

    assertThat(sendingDeviceContainer.visibility).isEqualTo(View.GONE)
    assertThat(sendingDevice.visibility).isEqualTo(View.GONE)
    assertThat(sendingDeviceCopy.visibility).isEqualTo(View.GONE)
  }

  @Test
  fun rebindingFromVerifiedToUnknownHidesRowAndClearsCopyListeners() {
    val verified = FakeMessageRecords.buildMediaMmsMessageRecord(
      sourceKind = MessageSourceKind.INCOMING_CIPHER,
      sourceDeviceId = 3
    )
    val unknown = FakeMessageRecords.buildMediaMmsMessageRecord(
      recipientDeviceId = 3,
      sourceKind = MessageSourceKind.UNKNOWN,
      sourceDeviceId = null
    )

    holder.bindSendingDevice(verified)
    assertThat(sendingDeviceContainer.visibility).isEqualTo(View.VISIBLE)

    holder.bindSendingDevice(unknown)

    assertThat(sendingDeviceContainer.visibility).isEqualTo(View.GONE)
    assertThat(sendingDevice.visibility).isEqualTo(View.GONE)
    assertThat(sendingDeviceCopy.visibility).isEqualTo(View.GONE)

    clipboardManager.setPrimaryClip(ClipData.newPlainText("seed", "unchanged"))
    sendingDeviceCopy.performClick()
    sendingDevice.performLongClick()
    assertThat(clipboardText()).isEqualTo("unchanged")
  }

  private fun assertOnlyLabelItalicized(spanned: Spanned, label: String) {
    val italicSpans = spanned.getSpans(0, spanned.length, StyleSpan::class.java)
      .filter { (it.style and Typeface.ITALIC) != 0 }

    assertThat(italicSpans).isNotEmpty()
    italicSpans.forEach { span ->
      assertThat(spanned.getSpanStart(span)).isEqualTo(0)
      assertThat(spanned.getSpanEnd(span)).isEqualTo(label.length)
    }
  }

  private fun clipboardText(): String {
    return clipboardManager.primaryClip!!.getItemAt(0).text.toString()
  }
}
