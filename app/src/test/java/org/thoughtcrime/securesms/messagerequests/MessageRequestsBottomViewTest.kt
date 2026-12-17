/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messagerequests

import android.app.Application
import android.view.ContextThemeWrapper
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider.getApplicationContext
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import com.google.android.material.button.MaterialButton
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.database.RecipientDatabaseTestUtils
import org.thoughtcrime.securesms.database.RecipientTable
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.util.visible

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MessageRequestsBottomViewTest {

  private lateinit var context: ContextThemeWrapper
  private lateinit var view: MessageRequestsBottomView
  private lateinit var recipient: Recipient

  private val question: TextView
    get() = view.findViewById(R.id.message_request_question)

  private val accept: MaterialButton
    get() = view.findViewById(R.id.message_request_accept)

  private val refresh: MaterialButton
    get() = view.findViewById(R.id.message_request_refresh)

  private val block: MaterialButton
    get() = view.findViewById(R.id.message_request_block)

  private val unblock: MaterialButton
    get() = view.findViewById(R.id.message_request_unblock)

  @Before
  fun setUp() {
    context = ContextThemeWrapper(getApplicationContext(), R.style.Signal_DayNight)
    view = MessageRequestsBottomView(context)
    recipient = RecipientDatabaseTestUtils.createRecipient(
      resolved = true,
      groupId = GroupId.v2(GroupMasterKey(ByteArray(32) { 3 })),
      groupType = RecipientTable.RecipientType.GV2
    )
  }

  @Test
  fun `held GV2 add checking shows unchecked copy and review membership button`() {
    val state = MessageRequestState(
      state = MessageRequestState.State.GROUP_V2_ADD,
      reportedAsSpam = false,
      consentToken = null,
      isGroupAdmissionHeld = true
    )

    var refreshClicked = false
    view.setRefreshOnClickListener { refreshClicked = true }
    view.setMessageRequestData(recipient, state)

    assertThat(question.text.toString()).isEqualTo(
      context.getString(R.string.MessageRequestBottomView_group_admission_checking)
    )
    assertThat(accept.visible).isFalse()
    assertThat(refresh.visible).isTrue()
    assertThat(refresh.text.toString()).isEqualTo(context.getString(R.string.GroupAdmission__refresh_membership))
    assertThat(block.visible).isTrue()
    assertThat(unblock.visible).isFalse()

    refresh.performClick()
    assertThat(refreshClicked).isTrue()
  }

  @Test
  fun `held GV2 invite checking shows unchecked copy and hides accept`() {
    val state = MessageRequestState(
      state = MessageRequestState.State.GROUP_V2_INVITE,
      reportedAsSpam = false,
      consentToken = null,
      isGroupAdmissionHeld = true
    )

    view.setMessageRequestData(recipient, state)

    assertThat(question.text.toString()).isEqualTo(
      context.getString(R.string.MessageRequestBottomView_group_admission_checking)
    )
    assertThat(accept.visible).isFalse()
    assertThat(refresh.visible).isTrue()
  }

  @Test
  fun `held GV2 add review shows held review copy and accept button`() {
    val state = MessageRequestState(
      state = MessageRequestState.State.GROUP_V2_ADD,
      reportedAsSpam = false,
      consentToken = "acct/gen/member:5",
      isGroupAdmissionHeld = true
    )

    view.setMessageRequestData(recipient, state)

    assertThat(question.text.toString()).isEqualTo(
      context.getString(R.string.MessageRequestBottomView_group_admission_review)
    )
    assertThat(accept.visible).isTrue()
    assertThat(accept.text.toString()).isEqualTo(context.getString(R.string.MessageRequestBottomView_accept))
    assertThat(refresh.visible).isFalse()
  }

  @Test
  fun `held GV2 invite review shows held review copy and accept button`() {
    val state = MessageRequestState(
      state = MessageRequestState.State.GROUP_V2_INVITE,
      reportedAsSpam = false,
      consentToken = "acct/gen/invite:1",
      isGroupAdmissionHeld = true
    )

    view.setMessageRequestData(recipient, state)

    assertThat(question.text.toString()).isEqualTo(
      context.getString(R.string.MessageRequestBottomView_group_admission_review)
    )
    assertThat(accept.visible).isTrue()
    assertThat(accept.text.toString()).isEqualTo(context.getString(R.string.MessageRequestBottomView_accept))
    assertThat(refresh.visible).isFalse()
  }

  @Test
  fun `normal GV2 add keeps upstream copy and hides refresh button`() {
    val state = MessageRequestState(
      state = MessageRequestState.State.GROUP_V2_ADD,
      reportedAsSpam = false,
      consentToken = null,
      isGroupAdmissionHeld = false
    )

    view.setMessageRequestData(recipient, state)

    assertThat(question.text.toString()).isEqualTo(
      context.getString(R.string.MessageRequestBottomView_join_this_group_they_wont_know_youve_seen_their_messages_until_you_accept)
    )
    assertThat(accept.visible).isTrue()
    assertThat(refresh.visible).isFalse()
  }

  @Test
  fun `normal GV2 invite keeps upstream copy and hides refresh button`() {
    val state = MessageRequestState(
      state = MessageRequestState.State.GROUP_V2_INVITE,
      reportedAsSpam = false,
      consentToken = null,
      isGroupAdmissionHeld = false
    )

    view.setMessageRequestData(recipient, state)

    assertThat(question.text.toString()).isEqualTo(
      context.getString(R.string.MessageRequestBottomView_do_you_want_to_join_this_group_you_wont_see_their_messages)
    )
    assertThat(accept.visible).isTrue()
    assertThat(refresh.visible).isFalse()
  }

  @Test
  fun `blocked group hides both accept and refresh buttons`() {
    val state = MessageRequestState(
      state = MessageRequestState.State.BLOCKED_GROUP,
      reportedAsSpam = false,
      consentToken = null,
      isGroupAdmissionHeld = true
    )

    view.setMessageRequestData(recipient, state)

    assertThat(question.text.toString()).isEqualTo(
      context.getString(R.string.MessageRequestBottomView_unblock_this_group_and_share_your_name_and_photo_with_its_members)
    )
    assertThat(accept.visible).isFalse()
    assertThat(refresh.visible).isFalse()
    assertThat(block.visible).isFalse()
    assertThat(unblock.visible).isTrue()
  }
}
