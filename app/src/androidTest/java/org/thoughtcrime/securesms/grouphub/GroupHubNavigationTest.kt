package org.thoughtcrime.securesms.grouphub

import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.widget.TextView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.fragment.app.FragmentManager
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.util.ExpirationUtil
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.signal.storageservice.storage.protos.groups.AccessControl
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroup
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.conversation.v2.ConversationFragment
import org.thoughtcrime.securesms.database.DraftTable
import org.thoughtcrime.securesms.database.MessageType
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.groups.v2.GroupInviteLinkUrl
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.GroupTestingUtils.asMember
import org.thoughtcrime.securesms.testing.SignalActivityRule
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class GroupHubNavigationTest {
  @get:Rule val harness = SignalActivityRule(othersCount = 1, networkEnabled = false)
  @get:Rule val compose = createEmptyComposeRule()

  @Test
  fun writingASecondAccountPreservesTheFirstAccountsHubs() {
    val oldHubs = SignalStore.misc.groupHubs
    val original = GroupHub(name = "First hub", general = "shared-id", subgroups = listOf("first-subgroup"))
    val second = GroupHub(name = "Second hub", general = "shared-id", subgroups = listOf("second-subgroup"))
    var currentAccount = "account-one"
    val firstStore = GroupHubStore("account-one") { currentAccount }
    val secondStore = GroupHubStore("account-two") { currentAccount }

    try {
      SignalStore.misc.groupHubs = """{"account":"account-one","hubs":[{"name":"First hub","general":"shared-id","subgroups":["first-subgroup"]}]}"""
      assertEquals(listOf(original), firstStore.read())

      currentAccount = "account-two"
      assertEquals(emptyList<GroupHub>(), secondStore.read())
      assertTrue(runCatching { firstStore.save(original, isEditing = true) }.isFailure)
      secondStore.save(second, isEditing = false)
      assertEquals(listOf(second), secondStore.read())

      currentAccount = "account-one"
      assertEquals(listOf(original), firstStore.read())
    } finally {
      SignalStore.misc.groupHubs = oldHubs
    }
  }

  @Test
  fun organizesExistingChatsWithTwoStepEditorEnrichedListsAndToolbarShortcut() {
    assumeTrue("Requires TrailBlazer Beta groupHubs", CollieFlags.groupHubs)
    val general = insertGroup("Neighborhood General")
    val included = insertGroup("Trail Cleanup", linkEnabled = true)
    val omitted = insertGroup("Book Swap")
    val garden = insertGroup("Community Garden")
    val bike = insertGroup("Bike Commuters")
    val farmersMarket = insertGroup("Farmers Market")
    insertGroup("Coffee Meetup")
    insertGroup("Dog Park")
    insertGroup("Tool Library")
    insertGroup("Parent Network")
    insertGroup("Emergency Prep")
    insertGroup("Movie Night")

    val link = checkNotNull(included.link)
    val expectedDirectory = "Group directory\n\nTrail Cleanup\n$link"
    val generalTimerSeconds = 3_600
    SignalDatabase.recipients.setExpireMessagesForGroup(general.recipientId, generalTimerSeconds)
    val timerDescription = ExpirationUtil.getExpirationDisplayValue(harness.context, generalTimerSeconds)
    val oldSecurity = SignalStore.settings.isScreenSecurityEnabled
    val oldHubs = SignalStore.misc.groupHubs
    SignalStore.settings.isScreenSecurityEnabled = false

    try {
      SignalStore.misc.groupHubs = """{"account":"a-different-account","hubs":[{"id":"other","name":"Other account hub","general":"foreign","subgroups":[]}]}"""

      // 1. MainToolbar shortcut is absent with 0 configured hubs; overflow menu entry opens Group Hubs.
      openChats()
      val overflow = harness.context.getString(R.string.MainToolbar__more_options_content_description)
      compose.waitUntil(15_000) { compose.onAllNodes(hasContentDescription(overflow)).fetchSemanticsNodes().isNotEmpty() }
      compose.onNodeWithTag("main_toolbar_group_hubs").assertDoesNotExist()
      openHubsFromOverflow()

      // 2. Illustrated empty state when 0 hubs exist.
      awaitText("Organize related groups")
      compose.onNodeWithText("Other account hub").assertDoesNotExist()
      compose.onNodeWithText("Group related chats under one main group for quick switching.").assertIsDisplayed()
      compose.onNodeWithText("Only on this device").assertIsDisplayed()
      compose.onNodeWithText("New hub").assertIsDisplayed()
      screenshot("after-empty-state")

      // 3. Unsaved editor selections are not restored across recreate() (account isolation).
      compose.onNodeWithText("New hub").performClick()
      awaitText("Choose the main group for this hub. Only on this device.")
      val radioRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
      compose.onNodeWithTag("group-hub-list").performScrollToNode(hasText("Movie Night") and radioRole)
      compose.onNode(hasText("Movie Night") and radioRole).performClick()
      compose.runOnUiThread {
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
          .filterIsInstance<GroupHubActivity>()
          .single()
          .recreate()
      }
      awaitText("Organize related groups")

      // 4. 2-step creation flow with 12 seeded groups: sticky search, pinned Next/Save footer, Back & reset.
      compose.onNodeWithText("New hub").performClick()
      awaitText("Choose the main group for this hub. Only on this device.")
      compose.onNodeWithText("Next").assertIsDisplayed().assertIsNotEnabled()

      // Test search with no matches + clear.
      compose.onNodeWithTag("group-hub-search").performTextInput("zzzzz")
      awaitText("No groups match your search.")
      compose.onNodeWithContentDescription("Clear search").performClick()

      // Filter to select Neighborhood General, then clear so the full scrollable list + pinned Next are visible.
      compose.onNodeWithTag("group-hub-search").performTextInput("Neighborhood")
      compose.onNode(hasText("Neighborhood General") and radioRole).performClick()
      // Verify pinned Next remains visible even while IME is open.
      compose.onNodeWithText("Next").assertIsDisplayed().assertIsEnabled()
      compose.onNodeWithContentDescription("Clear search").performClick()
      Espresso.closeSoftKeyboard()
      compose.onNodeWithText("Next").assertIsDisplayed().assertIsEnabled()
      screenshot("after-editor-step1")

      // Advance to Step 2 and verify sticky search + selection count persistence + Back reset.
      compose.onNodeWithText("Next").performClick()
      awaitText("Choose rooms to open from Neighborhood General. Only on this device.")
      compose.onNodeWithText("0 rooms selected").assertIsDisplayed()

      compose.onNodeWithTag("group-hub-search").performTextInput("Trail")
      compose.onNode(hasText("Trail Cleanup") and isToggleable()).performClick()
      compose.onNodeWithText("1 room selected").assertIsDisplayed()
      compose.onNodeWithContentDescription("Clear search").performClick()
      compose.onNodeWithText("1 room selected").assertIsDisplayed()

      // Going Back and switching General resets previously selected rooms.
      compose.onNodeWithText("Back").performClick()
      awaitText("Choose the main group for this hub. Only on this device.")
      compose.onNodeWithTag("group-hub-list").performScrollToNode(hasText("Movie Night") and radioRole)
      compose.onNode(hasText("Movie Night") and radioRole).performClick()
      compose.onNodeWithText("Next").performClick()
      awaitText("Choose rooms to open from Movie Night. Only on this device.")
      compose.onNodeWithText("0 rooms selected").assertIsDisplayed()

      // Return to Step 1, re-select Neighborhood General, advance to Step 2 and select 3 rooms.
      compose.onNodeWithText("Back").performClick()
      awaitText("Choose the main group for this hub. Only on this device.")
      compose.onNodeWithTag("group-hub-list").performScrollToNode(hasText("Neighborhood General") and radioRole)
      compose.onNode(hasText("Neighborhood General") and radioRole).performClick()
      compose.onNodeWithText("Next").performClick()
      awaitText("Choose rooms to open from Neighborhood General. Only on this device.")

      for (roomName in listOf("Trail Cleanup", "Book Swap", "Community Garden")) {
        val matcher = hasText(roomName) and isToggleable()
        compose.onNodeWithTag("group-hub-list").performScrollToNode(matcher)
        compose.onNode(matcher).performClick()
      }
      Espresso.closeSoftKeyboard()
      compose.onNodeWithText("3 rooms selected").assertIsDisplayed()
      screenshot("after-editor-step2")

      compose.onNodeWithText("Save").performClick()
      awaitText("Share directory")
      compose.onNodeWithText("3 rooms").assertIsDisplayed()

      // 5. Seed unread messages on Trail Cleanup (3) and mark Book Swap forced unread -> verify live unread pills!
      insertIncomingMessages(included, count = 3)
      SignalDatabase.threads.setForcedUnread(listOf(omitted.threadId))
      compose.waitUntil(10_000) {
        compose.onAllNodes(hasContentDescription("3 unread messages")).fetchSemanticsNodes().isNotEmpty() &&
          compose.onAllNodes(hasContentDescription("Unread")).fetchSemanticsNodes().isNotEmpty()
      }
      compose.onNodeWithContentDescription("3 unread messages").assertIsDisplayed()
      compose.onNodeWithContentDescription("Unread").assertIsDisplayed()
      screenshot("after-hub-detail")

      // 6. Edit existing hub opens directly on Step 2 ("Edit rooms for Neighborhood General", no Back footer button).
      clickRow("Edit rooms")
      awaitText("Edit rooms for Neighborhood General")
      compose.onNodeWithText("3 rooms selected").assertIsDisplayed()
      compose.onNodeWithText("Back").assertDoesNotExist()
      val gardenCheckbox = hasText("Community Garden") and isToggleable()
      compose.onNodeWithTag("group-hub-list").performScrollToNode(gardenCheckbox)
      compose.onNode(gardenCheckbox).performClick()
      compose.onNodeWithText("2 rooms selected").assertIsDisplayed()
      compose.onNodeWithText("Save").performClick()
      awaitText("Share directory")
      compose.onNodeWithText("2 rooms").assertIsDisplayed()

      // 7. Create a second hub with a forced-unread room so Hub List shows both numeric & dot unread aggregation.
      compose.onNodeWithContentDescription("Back").performClick()
      awaitText("Only on this device")
      compose.onNodeWithContentDescription("New hub").performClick()
      awaitText("Choose the main group for this hub. Only on this device.")
      compose.onNode(hasText("Neighborhood General") and radioRole).assertDoesNotExist()
      compose.onNodeWithTag("group-hub-list").performScrollToNode(hasText("Community Garden") and radioRole)
      compose.onNode(hasText("Community Garden") and radioRole).performClick()
      compose.onNodeWithText("Next").performClick()
      awaitText("Choose rooms to open from Community Garden. Only on this device.")
      val marketCheckbox = hasText("Farmers Market") and isToggleable()
      compose.onNodeWithTag("group-hub-list").performScrollToNode(marketCheckbox)
      compose.onNode(marketCheckbox).performClick()
      compose.onNodeWithText("Save").performClick()
      awaitText("Share directory")
      SignalDatabase.threads.setForcedUnread(listOf(farmersMarket.threadId))
      compose.onNodeWithContentDescription("Back").performClick()

      compose.waitUntil(10_000) {
        compose.onAllNodes(hasText("Neighborhood General")).fetchSemanticsNodes().isNotEmpty() &&
          compose.onAllNodes(hasText("Community Garden")).fetchSemanticsNodes().isNotEmpty() &&
          compose.onAllNodes(hasContentDescription("3 unread messages")).fetchSemanticsNodes().isNotEmpty() &&
          compose.onAllNodes(hasContentDescription("Unread")).fetchSemanticsNodes().isNotEmpty()
      }
      compose.onNodeWithText("2 rooms").assertIsDisplayed()
      compose.onNodeWithText("1 room").assertIsDisplayed()
      screenshot("after-hub-list")

      // 8. Return to MainActivity: verify conditional 1-tap MainToolbar shortcut appears and opens Group Hubs directly.
      openChats()
      compose.waitUntil(15_000) {
        compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, "main_toolbar_group_hubs"))
          .fetchSemanticsNodes().isNotEmpty()
      }
      compose.onNodeWithTag("main_toolbar_group_hubs").assertIsDisplayed()
      screenshot("after-main-toolbar-shortcut")
      compose.onNodeWithTag("main_toolbar_group_hubs").performClick()
      awaitText("Neighborhood General")
      compose.onNodeWithText("Community Garden").assertIsDisplayed()

      // 9. Duplicate-save guard preserves existing hub details.
      val store = GroupHubStore(checkNotNull(SignalStore.account.aci).toString())
      store.save(GroupHub(name = "Duplicate", general = general.groupId, subgroups = emptyList()), isEditing = false)
      assertEquals("Neighborhood General", store.read().first { it.general == general.groupId }.name)

      // 10. Group Info forGeneral on an unconfigured group opens directly on Step 2.
      val bikeIntent = ConversationIntents.createBuilderSync(harness.context, bike.recipientId, bike.threadId).build()
      harness.context.startActivity(bikeIntent)
      awaitConversation(bike.threadId) { conversation ->
        conversation.findConversationTitle()?.performClick() == true
      }
      clickGroupInfoHub()
      awaitText("Choose rooms to open from Bike Commuters. Only on this device.")
      compose.onNodeWithText("Choose the main group for this hub. Only on this device.").assertDoesNotExist()
      compose.onNodeWithText("Back").assertDoesNotExist()
      compose.onNodeWithContentDescription("Back").performClick()

      // 11. Group Info forGeneral on existing hub opens Hub Detail, room navigation, Share Directory & composer staging.
      val generalIntent = ConversationIntents.createBuilderSync(harness.context, general.recipientId, general.threadId).build()
      harness.context.startActivity(generalIntent)
      awaitConversation(general.threadId) { conversation ->
        conversation.findConversationTitle()?.performClick() == true
      }
      clickGroupInfoHub()
      awaitText("Share directory")
      compose.onAllNodes(hasText("Neighborhood General")).assertCountEquals(3) // TopAppBar, header, General row
      clickRow("Trail Cleanup")
      awaitConversation(included.threadId) { true }

      // Return to Hub Detail and verify Share Directory preview + draft collision + General composer staging.
      openChats()
      compose.waitUntil(15_000) {
        compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, "main_toolbar_group_hubs"))
          .fetchSemanticsNodes().isNotEmpty()
      }
      compose.onNodeWithTag("main_toolbar_group_hubs").performClick()
      awaitText("Neighborhood General")
      clickRow("Neighborhood General")
      awaitText("Share directory")
      clickRow("Share directory")
      clickRow("Trail Cleanup")
      clickRow("Include invite link")
      clickRow("Preview directory")
      compose.onNodeWithText("General chat: Neighborhood General").assertIsDisplayed()
      compose.onNodeWithText(expectedDirectory).assertIsDisplayed()
      compose.onNodeWithText("Book Swap").assertDoesNotExist()

      val existingDraft = DraftTable.Draft(DraftTable.Draft.TEXT, "An unrelated draft")
      SignalDatabase.drafts.replaceDrafts(general.threadId, listOf(existingDraft))
      clickRow("Open General composer")
      compose.waitUntil(10_000) {
        compose.onAllNodes(hasText("General already has a draft. Send or clear that draft first.")).fetchSemanticsNodes().isNotEmpty()
      }
      assertEquals("An unrelated draft", SignalDatabase.drafts.getDrafts(general.threadId).single().value)
      compose.onNodeWithText(harness.context.getString(android.R.string.ok)).performClick()
      SignalDatabase.drafts.clearDrafts(general.threadId)
      clickRow("Share directory")
      clickRow("Trail Cleanup")
      clickRow("Include invite link")
      clickRow("Preview directory")
      clickRow("Open General composer")

      awaitConversation(general.threadId) { conversation ->
        val editor = conversation.requireView().findViewById<TextView>(R.id.embedded_text_editor)
        val timer = conversation.requireView().findViewById<TextView>(R.id.expiration_badge)
        editor?.text?.toString() == expectedDirectory &&
          timer?.isShown == true &&
          timer.contentDescription?.toString() == timerDescription
      }
      assertEquals(generalTimerSeconds, Recipient.resolved(general.recipientId).expiresInSeconds)
      assertEquals(0, SignalDatabase.messages.getMessageCountForThread(general.threadId))
      assertEquals(3, SignalDatabase.messages.getMessageCountForThread(included.threadId))
      assertEquals(0, SignalDatabase.messages.getMessageCountForThread(omitted.threadId))
    } finally {
      SignalStore.settings.isScreenSecurityEnabled = oldSecurity
      SignalStore.misc.groupHubs = oldHubs
    }
  }

  private fun ConversationFragment.findConversationTitle(): View? {
    return view?.findViewById(R.id.conversation_title_view)
  }

  private fun awaitText(text: String) {
    compose.waitUntil(15_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
  }

  private fun scrollToGroupInfoHub() {
    val soundsTitle = harness.context.getString(R.string.ConversationSettingsFragment__sounds_and_notifications)
    val groupInfoScroller = hasScrollAction() and hasAnyDescendant(hasText(soundsTitle))
    compose.waitUntil(15_000) {
      compose.onAllNodes(hasText("Group hub")).fetchSemanticsNodes().isNotEmpty() ||
        compose.onAllNodes(groupInfoScroller).fetchSemanticsNodes().isNotEmpty()
    }
    if (compose.onAllNodes(hasText("Group hub")).fetchSemanticsNodes().isEmpty()) {
      val scrollerId = compose.onNode(groupInfoScroller).fetchSemanticsNode().id
      val scrollerIndex = compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().indexOfFirst { it.id == scrollerId }
      check(scrollerIndex >= 0) { "Conversation settings scroller disappeared before scrolling to Group hub" }
      compose.onAllNodes(hasScrollAction())[scrollerIndex].performScrollToNode(hasText("Group hub"))
    }
    awaitText("Group hub")
  }

  private fun clickGroupInfoHub() {
    scrollToGroupInfoHub()
    compose.onNodeWithText("Group hub").performClick()
  }

  private fun openChats() {
    harness.context.startActivity(Intent(harness.context, MainActivity::class.java).apply {
      flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
    })
  }

  private fun openHubsFromOverflow() {
    val overflow = harness.context.getString(R.string.MainToolbar__more_options_content_description)
    compose.waitUntil(15_000) { compose.onAllNodes(hasContentDescription(overflow)).fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithContentDescription(overflow).performClick()
    awaitText("Group hubs")
    compose.onNodeWithText("Group hubs").performClick()
  }

  private fun awaitConversation(threadId: Long, isReady: (ConversationFragment) -> Boolean) {
    compose.waitUntil(15_000) {
      compose.runOnUiThread {
        val main = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
          .filterIsInstance<MainActivity>()
          .singleOrNull()
        val conversation = main?.let { visibleConversation(it.supportFragmentManager, threadId) }
        conversation != null && isReady(conversation)
      }
    }
  }

  private fun visibleConversation(fragments: FragmentManager, threadId: Long): ConversationFragment? {
    for (fragment in fragments.fragments) {
      if (!fragment.isAdded) continue
      if (fragment is ConversationFragment && fragment.view?.isShown == true &&
        ConversationIntents.readArgsFromBundle(fragment.requireArguments()).threadId == threadId
      ) {
        return fragment
      }
      visibleConversation(fragment.childFragmentManager, threadId)?.let { return it }
    }
    return null
  }

  private fun clickRow(text: String) {
    compose.onNodeWithTag("group-hub-list").performScrollToNode(hasText(text))
    compose.onNodeWithText(text).performClick()
  }

  private fun insertGroup(name: String, linkEnabled: Boolean = false): Fixture {
    val key = GroupMasterKey(Random.nextBytes(GroupMasterKey.SIZE))
    val group = DecryptedGroup.Builder()
      .title(name)
      .members(listOf(harness.self.asMember(), harness.others.single().asMember()))
      .accessControl(AccessControl(addFromInviteLink = if (linkEnabled) AccessControl.AccessRequired.ADMINISTRATOR else AccessControl.AccessRequired.UNSATISFIABLE))
      .inviteLinkPassword(if (linkEnabled) Random.nextBytes(16).toByteString() else okio.ByteString.EMPTY)
      .build()
    val groupId = checkNotNull(SignalDatabase.groups.create(key, group, null))
    val id = SignalDatabase.recipients.getOrInsertFromGroupId(groupId)
    SignalDatabase.recipients.setProfileSharing(id, true)
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(id))
    return Fixture(groupId, groupId.toString(), id, threadId, if (linkEnabled) GroupInviteLinkUrl.forGroup(key, group).url else null)
  }

  private fun insertIncomingMessages(fixture: Fixture, count: Int) {
    val sender = harness.others.single()
    val baseTime = System.currentTimeMillis() - count * 1_000L
    repeat(count) { index ->
      val time = baseTime + index * 1_000L
      SignalDatabase.messages.insertMessageInbox(
        IncomingMessage(
          type = MessageType.NORMAL,
          from = sender,
          groupId = fixture.parsedGroupId,
          body = "Update ${index + 1}",
          sentTimeMillis = time,
          receivedTimeMillis = time,
          serverTimeMillis = time,
          isUnidentified = true
        ),
        fixture.threadId
      )
    }
    SignalDatabase.threads.update(fixture.threadId, true)
  }

  private fun screenshot(name: String) {
    compose.waitForIdle()
    val copied = CountDownLatch(1)
    var copyResult = PixelCopy.ERROR_UNKNOWN
    val bitmap = compose.runOnUiThread {
      val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single()
      val view = activity.window.decorView
      Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { target ->
        PixelCopy.request(activity.window, target, { result ->
          copyResult = result
          copied.countDown()
        }, Handler(Looper.getMainLooper()))
      }
    }
    try {
      check(copied.await(5, TimeUnit.SECONDS) && copyResult == PixelCopy.SUCCESS) {
        "Could not capture $name (PixelCopy status $copyResult)"
      }
      val directory = checkNotNull(harness.context.getExternalFilesDir("group-hubs"))
      File(directory, "$name.png").outputStream().use { output ->
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
      }
    } finally {
      bitmap.recycle()
    }
  }

  private data class Fixture(
    val parsedGroupId: GroupId,
    val groupId: String,
    val recipientId: RecipientId,
    val threadId: Long,
    val link: String?
  )
}
