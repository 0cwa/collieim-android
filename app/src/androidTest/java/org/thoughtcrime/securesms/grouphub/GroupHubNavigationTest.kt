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
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.groups.v2.GroupInviteLinkUrl
import org.thoughtcrime.securesms.keyvalue.SignalStore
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
  fun organizesExistingChatsAndStagesOnlyPreviewedEntriesInGeneral() {
    assumeTrue("Requires TrailBlazer Beta groupHubs", CollieFlags.groupHubs)
    val general = insertGroup("Neighborhood General")
    val included = insertGroup("Trail Cleanup", linkEnabled = true)
    val omitted = insertGroup("Book Swap")
    val link = checkNotNull(included.link)
    val expected = "Group directory\n\nTrail Cleanup\n$link"
    val generalTimerSeconds = 3_600
    SignalDatabase.recipients.setExpireMessagesForGroup(general.recipientId, generalTimerSeconds)
    val timerDescription = ExpirationUtil.getExpirationDisplayValue(harness.context, generalTimerSeconds)
    val oldSecurity = SignalStore.settings.isScreenSecurityEnabled
    val oldHubs = SignalStore.misc.groupHubs
    SignalStore.settings.isScreenSecurityEnabled = false
    try {
      SignalStore.misc.groupHubs = """{"account":"a-different-account","hubs":[{"id":"other","name":"Other account hub","general":"foreign","subgroups":[]}]}"""
      openChats()
      openHubs()
      compose.onNodeWithText("Other account hub").assertDoesNotExist()
      clickRow("New hub")
      compose.onNodeWithText("Hub name").performTextInput("Unsaved neighborhood")
      compose.runOnUiThread {
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
          .filterIsInstance<GroupHubActivity>()
          .single()
          .recreate()
      }
      awaitHubList()
      compose.onNodeWithText("Unsaved neighborhood").assertDoesNotExist()
      compose.onNodeWithText("Back").performClick()

      val generalIntent = ConversationIntents.createBuilderSync(harness.context, general.recipientId, general.threadId).build()
      harness.context.startActivity(generalIntent)
      awaitConversation(general.threadId) { conversation ->
        conversation.findConversationTitle()?.performClick() == true
      }
      scrollToGroupInfoHub()
      screenshot("group-hub-group-info")
      clickGroupInfoHub()
      awaitText("Hub name")
      compose.onNodeWithText("Neighborhood General").assertIsDisplayed()
      compose.onNodeWithText("Choose a General chat").assertDoesNotExist()
      compose.onNodeWithText("Hub name").performTextInput("Neighborhood")
      // Scroll to the subgroup section before selecting rows that also appeared as General options.
      for (name in listOf("Trail Cleanup", "Book Swap")) {
        val matcher = hasText(name) and isToggleable()
        compose.onNodeWithTag("group-hub-list").performScrollToNode(matcher)
        compose.onNode(matcher).performClick()
      }
      clickRow("Save hub")
      compose.waitUntil(10_000) { compose.onAllNodes(hasText("Share directory")).fetchSemanticsNodes().isNotEmpty() }
      compose.onNodeWithText("Neighborhood General").assertIsDisplayed()
      screenshot("group-hub")

      // A stale second setup attempt must open the original hub without replacing its details.
      val store = GroupHubStore(checkNotNull(SignalStore.account.aci).toString())
      store.save(GroupHub(name = "Duplicate", general = general.groupId, subgroups = emptyList()), isEditing = false)
      assertEquals("Neighborhood", store.read().single().name)

      compose.onNodeWithText("Back").performClick()
      clickGroupInfoHub()
      awaitText("Share directory")
      compose.onNodeWithText("Neighborhood").assertIsDisplayed()
      clickRow("Trail Cleanup")
      awaitConversation(included.threadId) { true }

      openChats()
      openHubs()
      compose.onAllNodes(hasText("Neighborhood")).assertCountEquals(1)
      clickRow("New hub")
      compose.onNodeWithText("Choose a General chat").assertIsDisplayed()
      val generalOption = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
      compose.onNode(hasText("Trail Cleanup") and generalOption).assertIsDisplayed()
      compose.onNode(hasText("Neighborhood General") and generalOption).assertDoesNotExist()
      compose.onNodeWithText("Back").performClick()
      clickRow("Neighborhood")
      compose.onNodeWithText("Neighborhood General").assertIsDisplayed()
      clickRow("Share directory")
      clickRow("Trail Cleanup")
      clickRow("Include invite link")
      clickRow("Preview directory")
      compose.onNodeWithText("General chat: Neighborhood General").assertIsDisplayed()
      compose.onNodeWithText(expected).assertIsDisplayed()
      compose.onNodeWithText("Book Swap").assertDoesNotExist()
      screenshot("group-hub-directory-preview")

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
        editor?.text?.toString() == expected &&
          timer?.isShown == true &&
          timer.contentDescription?.toString() == timerDescription
      }
      assertEquals(generalTimerSeconds, Recipient.resolved(general.recipientId).expiresInSeconds)
      assertEquals(0, SignalDatabase.messages.getMessageCountForThread(general.threadId))
      assertEquals(0, SignalDatabase.messages.getMessageCountForThread(included.threadId))
      assertEquals(0, SignalDatabase.messages.getMessageCountForThread(omitted.threadId))
      screenshot("group-hub-general-composer")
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
    // The production conversation intent can switch tasks. Start clean without tracking
    // a specific ActivityScenario instance across that switch.
    harness.context.startActivity(Intent(harness.context, MainActivity::class.java).apply {
      flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
    })
  }

  private fun openHubs() {
    val overflow = harness.context.getString(R.string.MainToolbar__more_options_content_description)
    compose.waitUntil(15_000) { compose.onAllNodes(hasContentDescription(overflow)).fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithContentDescription(overflow).performClick()
    compose.onNodeWithText("Group hubs").performClick()
    awaitHubList()
  }

  private fun awaitHubList() {
    compose.waitUntil(10_000) { compose.onAllNodes(hasText("Organize existing Signal groups on this device.")).fetchSemanticsNodes().isNotEmpty() }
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
    return Fixture(groupId.toString(), id, threadId, if (linkEnabled) GroupInviteLinkUrl.forGroup(key, group).url else null)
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

  private data class Fixture(val groupId: String, val recipientId: RecipientId, val threadId: Long, val link: String?)
}
