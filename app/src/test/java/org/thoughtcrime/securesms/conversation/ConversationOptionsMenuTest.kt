/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation

import android.app.Application
import android.content.Context
import android.view.ContextThemeWrapper
import android.view.Menu
import android.view.MenuInflater
import androidx.appcompat.view.SupportMenuInflater
import androidx.appcompat.view.menu.MenuBuilder
import androidx.core.view.MenuItemCompat
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.reactivex.rxjava3.core.Observable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.signal.core.util.concurrent.LifecycleDisposable
import org.signal.core.util.logging.Log
import org.signal.storage.keyvalue.LabsValues
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.database.ThreadTable
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.messagerequests.MessageRequestState
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.EmptyLogger
import org.thoughtcrime.securesms.testutil.MockSignalStoreRule

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ConversationOptionsMenuTest {

  @get:Rule
  val signalStore = MockSignalStoreRule()

  private lateinit var context: Context
  private lateinit var menuInflater: MenuInflater
  private lateinit var expectedTooltip: String
  private lateinit var labs: LabsValues

  @Before
  fun setUp() {
    Log.initialize(EmptyLogger())
    context = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Signal_DayNight)
    menuInflater = SupportMenuInflater(context)
    expectedTooltip = context.getString(R.string.CallPermissions__calling_disabled_on_device)
    labs = mockk(relaxed = true) {
      every { individualChatPlaintextExport } returns false
    }
    every { SignalStore.labs } returns labs
  }

  @Test
  fun `pre-render 1to1 menu keeps call items visible but disabled with dimmed icon and tooltip when calling disabled`() {
    val menu = createMenu(
      snapshot = snapshot(recipient = individualRecipient(), isCallingDisabled = true),
      afterFirstRenderMode = false
    )

    assertCallItemDisabled(menu, R.id.menu_video_secure)
    assertCallItemDisabled(menu, R.id.menu_call_secure)
  }

  @Test
  fun `post-render 1to1 menu keeps call items visible but disabled with dimmed icon and tooltip when calling disabled`() {
    val menu = createMenu(
      snapshot = snapshot(recipient = individualRecipient(), isCallingDisabled = true),
      afterFirstRenderMode = true
    )

    assertCallItemDisabled(menu, R.id.menu_video_secure)
    assertCallItemDisabled(menu, R.id.menu_call_secure)
  }

  @Test
  fun `post-render 1to1 menu keeps call items enabled without disabled tooltip when calling allowed`() {
    val menu = createMenu(
      snapshot = snapshot(recipient = individualRecipient(), isCallingDisabled = false),
      afterFirstRenderMode = true
    )

    assertCallItemEnabled(menu, R.id.menu_video_secure)
    assertCallItemEnabled(menu, R.id.menu_call_secure)
  }

  @Test
  fun `pre-render gv2 menu keeps video item visible and disabled while keeping voice item hidden`() {
    val menu = createMenu(
      snapshot = snapshot(
        recipient = groupRecipient(),
        isActiveGroup = true,
        isActiveV2Group = true,
        isCallingDisabled = true
      ),
      afterFirstRenderMode = false
    )

    assertCallItemDisabled(menu, R.id.menu_video_secure)
    assertFalse(menu.findItem(R.id.menu_call_secure).isVisible)
  }

  @Test
  fun `post-render gv2 menu keeps video item visible and disabled when no active group call`() {
    val menu = createMenu(
      snapshot = snapshot(
        recipient = groupRecipient(),
        isActiveGroup = true,
        isActiveV2Group = true,
        hasActiveGroupCall = false,
        isCallingDisabled = true
      ),
      afterFirstRenderMode = true
    )

    assertCallItemDisabled(menu, R.id.menu_video_secure)
    assertNull(menu.findItem(R.id.menu_call_secure))
  }

  @Test
  fun `post-render gv2 menu hides video item when active group call join button is shown`() {
    val menu = createMenu(
      snapshot = snapshot(
        recipient = groupRecipient(),
        isActiveGroup = true,
        isActiveV2Group = true,
        hasActiveGroupCall = true,
        isCallingDisabled = true
      ),
      afterFirstRenderMode = true
    )

    assertFalse(menu.findItem(R.id.menu_video_secure).isVisible)
  }

  @Test
  fun `starred messages menu item is visible when labs flag is enabled for regular chat`() {
    every { labs.starredMessages } returns true

    val menu = createMenu(
      snapshot = snapshot(recipient = individualRecipient()),
      afterFirstRenderMode = true
    )

    val item = menu.findItem(R.id.menu_starred_messages)
    assertNotNull(item)
    assertTrue(item.isVisible)
    assertEquals("Starred messages", item.title.toString())
  }

  @Test
  fun `starred messages menu item is hidden when labs flag is disabled`() {
    every { labs.starredMessages } returns false

    val menu = createMenu(
      snapshot = snapshot(recipient = individualRecipient()),
      afterFirstRenderMode = true
    )

    val item = menu.findItem(R.id.menu_starred_messages)
    assertNotNull(item)
    assertFalse(item.isVisible)
  }

  @Test
  fun `starred messages menu item is hidden for release notes even when labs flag is enabled`() {
    every { labs.starredMessages } returns true

    val menu = createMenu(
      snapshot = snapshot(recipient = individualRecipient(isReleaseNotes = true)),
      afterFirstRenderMode = true
    )

    val item = menu.findItem(R.id.menu_starred_messages)
    assertNotNull(item)
    assertFalse(item.isVisible)
  }

  @Test
  fun `selecting starred messages menu item invokes onStarredMessages callback`() {
    every { labs.starredMessages } returns true

    val callback = mockk<ConversationOptionsMenu.Callback>(relaxed = true) {
      every { getSnapshot() } returns snapshot(recipient = individualRecipient())
    }
    val provider = ConversationOptionsMenu.Provider(
      context = context,
      callback = callback,
      lifecycleDisposable = LifecycleDisposable(),
      afterFirstRenderMode = true
    )
    val menu = MenuBuilder(context)
    provider.onCreateMenu(menu, menuInflater)

    val item = menu.findItem(R.id.menu_starred_messages)
    val handled = provider.onMenuItemSelected(item)

    assertTrue(handled)
    verify(exactly = 1) { callback.onStarredMessages() }
  }

  @Test
  fun `starred messages menu item is visible for Note to Self when labs flag is enabled`() {
    every { labs.starredMessages } returns true

    val menu = createMenu(
      snapshot = snapshot(recipient = individualRecipient(isSelf = true)),
      afterFirstRenderMode = true
    )

    val item = menu.findItem(R.id.menu_starred_messages)
    assertNotNull(item)
    assertTrue(item.isVisible)
    assertEquals("Starred messages", item.title.toString())
  }

  @Test
  fun `starred messages menu item is absent for unaccepted message request`() {
    every { labs.starredMessages } returns true

    val menu = createMenu(
      snapshot = snapshot(
        recipient = individualRecipient(),
        messageRequestState = MessageRequestState(MessageRequestState.State.INDIVIDUAL)
      ),
      afterFirstRenderMode = true
    )

    assertNull(menu.findItem(R.id.menu_starred_messages))
  }

  private fun createMenu(
    snapshot: ConversationOptionsMenu.Snapshot,
    afterFirstRenderMode: Boolean
  ): Menu {
    val callback = mockk<ConversationOptionsMenu.Callback>(relaxed = true) {
      every { getSnapshot() } returns snapshot
    }
    val provider = ConversationOptionsMenu.Provider(
      context = context,
      callback = callback,
      lifecycleDisposable = LifecycleDisposable(),
      afterFirstRenderMode = afterFirstRenderMode
    )
    val menu = MenuBuilder(context)
    provider.onCreateMenu(menu, menuInflater)
    return menu
  }

  private fun assertCallItemDisabled(menu: Menu, itemId: Int) {
    val item = menu.findItem(itemId)
    assertTrue("Expected item $itemId to remain visible", item.isVisible)
    assertFalse("Expected item $itemId to be disabled", item.isEnabled)
    assertEquals(ConversationOptionsMenu.DISABLED_MENU_ICON_ALPHA, item.icon?.alpha)
    assertEquals(expectedTooltip, MenuItemCompat.getTooltipText(item)?.toString())
    val contentDescription = MenuItemCompat.getContentDescription(item)?.toString() ?: ""
    assertTrue("Expected contentDescription '$contentDescription' to include '$expectedTooltip'", contentDescription.contains(expectedTooltip))
  }

  private fun assertCallItemEnabled(menu: Menu, itemId: Int) {
    val item = menu.findItem(itemId)
    assertTrue("Expected item $itemId to be visible", item.isVisible)
    assertTrue("Expected item $itemId to be enabled", item.isEnabled)
    assertEquals(ConversationOptionsMenu.ENABLED_MENU_ICON_ALPHA, item.icon?.alpha)
    assertNull(MenuItemCompat.getTooltipText(item))
    assertNull(MenuItemCompat.getContentDescription(item))
  }

  private fun snapshot(
    recipient: Recipient,
    isPushAvailable: Boolean = true,
    isActiveGroup: Boolean = false,
    isActiveV2Group: Boolean = false,
    isInActiveGroup: Boolean = false,
    hasActiveGroupCall: Boolean = false,
    messageRequestState: MessageRequestState = MessageRequestState.NONE,
    isCallingDisabled: Boolean = false
  ): ConversationOptionsMenu.Snapshot {
    return ConversationOptionsMenu.Snapshot(
      recipient = recipient,
      isPushAvailable = isPushAvailable,
      canShowAsBubble = Observable.just(false),
      isActiveGroup = isActiveGroup,
      isActiveV2Group = isActiveV2Group,
      isInActiveGroup = isInActiveGroup,
      hasActiveGroupCall = hasActiveGroupCall,
      distributionType = ThreadTable.DistributionTypes.DEFAULT,
      threadId = 1L,
      messageRequestState = messageRequestState,
      isInBubble = false,
      isCallingDisabled = isCallingDisabled
    )
  }

  private fun individualRecipient(
    isReleaseNotes: Boolean = false,
    isSelf: Boolean = false
  ): Recipient {
    return mockk(relaxed = true) {
      every { isGroup } returns false
      every { this@mockk.isSelf } returns isSelf
      every { isBlocked } returns false
      every { this@mockk.isReleaseNotes } returns isReleaseNotes
      every { isMuted } returns false
      every { expiresInSeconds } returns 0
      every { contactUri } returns null
      every { hasE164 } returns false
      every { shouldShowE164 } returns false
    }
  }

  private fun groupRecipient(): Recipient {
    return mockk(relaxed = true) {
      every { isGroup } returns true
      every { isSelf } returns false
      every { isBlocked } returns false
      every { isReleaseNotes } returns false
      every { isMuted } returns false
      every { expiresInSeconds } returns 0
      every { contactUri } returns null
      every { hasE164 } returns false
      every { shouldShowE164 } returns false
    }
  }
}
