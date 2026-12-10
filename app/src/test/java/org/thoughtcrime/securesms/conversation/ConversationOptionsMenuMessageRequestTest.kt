/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.MenuInflater
import androidx.test.core.app.ApplicationProvider.getApplicationContext
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.reactivex.rxjava3.core.Observable
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.fakes.RoboMenu
import org.signal.core.util.concurrent.LifecycleDisposable
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.database.RecipientDatabaseTestUtils
import org.thoughtcrime.securesms.database.RecipientTable
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.messagerequests.MessageRequestState
import org.thoughtcrime.securesms.recipients.Recipient

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ConversationOptionsMenuMessageRequestTest {

  private lateinit var context: ContextThemeWrapper
  private lateinit var recipient: Recipient
  private lateinit var callback: ConversationOptionsMenu.Callback
  private lateinit var provider: ConversationOptionsMenu.Provider

  @Before
  fun setUp() {
    context = ContextThemeWrapper(getApplicationContext(), R.style.Signal_DayNight)
    recipient = RecipientDatabaseTestUtils.createRecipient(
      resolved = true,
      groupId = GroupId.v2(GroupMasterKey(ByteArray(32) { 9 })),
      groupType = RecipientTable.RecipientType.GV2
    )
    callback = mockk(relaxed = true)
    provider = ConversationOptionsMenu.Provider(context, callback, LifecycleDisposable())
  }

  @Test
  fun `overflow menu hides accept when group admission is checking`() {
    val state = MessageRequestState(
      state = MessageRequestState.State.GROUP_V2_ADD,
      reportedAsSpam = false,
      consentToken = null,
      isGroupAdmissionHeld = true
    )
    every { callback.getSnapshot() } returns snapshot(state)

    val menu = RoboMenu(context)
    provider.onCreateMenu(menu, MenuInflater(context))

    assertThat(menu.findItem(R.id.menu_accept).isVisible).isFalse()
    assertThat(menu.findItem(R.id.menu_unblock).isVisible).isFalse()
    assertThat(menu.findItem(R.id.menu_block).isVisible).isTrue()
    assertThat(menu.findItem(R.id.menu_delete_chat).isVisible).isTrue()
  }

  @Test
  fun `overflow menu hides accept for held invite while checking`() {
    val state = MessageRequestState(
      state = MessageRequestState.State.GROUP_V2_INVITE,
      reportedAsSpam = false,
      consentToken = null,
      isGroupAdmissionHeld = true
    )
    every { callback.getSnapshot() } returns snapshot(state)

    val menu = RoboMenu(context)
    provider.onCreateMenu(menu, MenuInflater(context))

    assertThat(menu.findItem(R.id.menu_accept).isVisible).isFalse()
  }

  @Test
  fun `overflow menu shows accept and forwards consent token when group admission is ready for review`() {
    val state = MessageRequestState(
      state = MessageRequestState.State.GROUP_V2_ADD,
      reportedAsSpam = false,
      consentToken = "acct/gen/member:5",
      isGroupAdmissionHeld = true
    )
    every { callback.getSnapshot() } returns snapshot(state)

    val menu = RoboMenu(context)
    provider.onCreateMenu(menu, MenuInflater(context))

    assertThat(menu.findItem(R.id.menu_accept).isVisible).isTrue()
    assertThat(provider.onMenuItemSelected(menu.findItem(R.id.menu_accept))).isTrue()
    verify(exactly = 1) { callback.handleMessageRequestAccept("acct/gen/member:5") }
  }

  @Test
  fun `overflow menu hides accept and block for blocked group`() {
    val state = MessageRequestState(
      state = MessageRequestState.State.BLOCKED_GROUP,
      reportedAsSpam = false,
      consentToken = null,
      isGroupAdmissionHeld = true
    )
    every { callback.getSnapshot() } returns snapshot(state)

    val menu = RoboMenu(context)
    provider.onCreateMenu(menu, MenuInflater(context))

    assertThat(menu.findItem(R.id.menu_accept).isVisible).isFalse()
    assertThat(menu.findItem(R.id.menu_block).isVisible).isFalse()
    assertThat(menu.findItem(R.id.menu_unblock).isVisible).isTrue()
  }

  private fun snapshot(state: MessageRequestState): ConversationOptionsMenu.Snapshot {
    return ConversationOptionsMenu.Snapshot(
      recipient = recipient,
      isPushAvailable = true,
      canShowAsBubble = Observable.just(false),
      isActiveGroup = true,
      isActiveV2Group = true,
      isInActiveGroup = false,
      hasActiveGroupCall = false,
      distributionType = 0,
      threadId = 42L,
      messageRequestState = state,
      isInBubble = false
    )
  }
}
