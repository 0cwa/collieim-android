/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.chats.folders

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.CoreUiDependenciesRule
import org.signal.core.ui.compose.theme.SignalTheme
import org.thoughtcrime.securesms.collie.criteria.CollieCriteriaSpec
import org.thoughtcrime.securesms.collie.criteria.CriteriaCondition
import org.thoughtcrime.securesms.collie.criteria.CriteriaDomain
import org.thoughtcrime.securesms.collie.criteria.CriteriaField
import org.thoughtcrime.securesms.collie.criteria.CriteriaOperator
import org.thoughtcrime.securesms.collie.criteria.CriteriaValue
import org.thoughtcrime.securesms.collie.criteria.MatchGroup
import org.thoughtcrime.securesms.collie.criteria.SmartChatTabsCriteriaBridge
import org.thoughtcrime.securesms.collie.criteria.ui.CollieRuleBuilderTestTags
import org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderEvent
import org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderReducer
import org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderState
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.recipients.Recipient

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CollieCreateFolderAdvancedRulesTest {

  @get:Rule
  val compose = createComposeRule()

  @get:Rule
  val dependencies = CoreUiDependenciesRule(ApplicationProvider.getApplicationContext())

  private val bookClub = CollieChatFacts(1L, 101L, CollieChatFacts.Kind.GROUP_V2, activeMemberCount = 6, isUnread = false, isMuted = false, title = "Book club")
  private val family = CollieChatFacts(2L, 102L, CollieChatFacts.Kind.GROUP_V2, activeMemberCount = 12, isUnread = false, isMuted = false, title = "Family")
  private val dana = CollieChatFacts(3L, 103L, CollieChatFacts.Kind.INDIVIDUAL, activeMemberCount = 0, isUnread = true, isMuted = false, title = "Dana Direct")

  @Before
  fun setUp() {
    mockkObject(CollieFlags)
    every { CollieFlags.smartChatTabs } returns true
    every { CollieFlags.criteriaRuleBuilder } returns true
  }

  @After
  fun tearDown() {
    unmockkObject(CollieFlags)
  }

  @Test
  fun `switching between simple and advanced rules compiles, previews exceptions, and restores simple draft`() {
    val original = ChatFolderRecord(
      id = 7L,
      name = "Small",
      showGroupChats = true,
      groupSizeRule = CollieGroupSizeRule(maxMembers = 6)
    )
    val familyRecipient = Recipient(id = RecipientId.from(102L))
    val initialState = ChatFoldersSettingsState(
      originalFolder = ChatFolder(original, includedRecipients = setOf(familyRecipient)),
      currentFolder = ChatFolder(original, includedRecipients = setOf(familyRecipient)),
      collieGroupRuleDraft = CollieGroupRuleDraft.from(original),
      collieChatFacts = listOf(bookClub, family, dana)
    )
    var state by mutableStateOf(initialState)

    compose.setContent {
      SignalTheme {
        CreateFolderScreen(
          state = state,
          focusRequester = FocusRequester(),
          isNewFolder = false,
          hasChanges = state.currentFolder != state.originalFolder,
          onEnterAdvancedRules = {
            val record = state.currentFolder.folderRecord
            val compiled = SmartChatTabsCriteriaBridge.fromRecord(record.copy(includedChats = emptyList(), excludedChats = emptyList()))?.spec
              ?: CollieCriteriaSpec.empty(CriteriaDomain.CHAT)
            val stripped = CollieChatFolderEvaluator.stripExceptions(compiled)
            state = state.copy(
              currentFolder = state.currentFolder.copy(folderRecord = record.copy(criteria = stripped)),
              collieRuleBuilderState = RuleBuilderState(stripped)
            )
          },
          onExitAdvancedRules = {
            state = state.copy(
              currentFolder = state.currentFolder.copy(folderRecord = state.currentFolder.folderRecord.copy(criteria = null)),
              collieRuleBuilderState = null
            )
          },
          onRuleBuilderEvent = { event ->
            val reduced = RuleBuilderReducer.reduce(state.collieRuleBuilderState!!, event)
            val stripped = CollieChatFolderEvaluator.stripExceptions(reduced.spec)
            state = state.copy(
              collieRuleBuilderState = reduced.copy(spec = stripped),
              currentFolder = state.currentFolder.copy(folderRecord = state.currentFolder.folderRecord.copy(criteria = stripped))
            )
          },
          previewItemAvatar = { Text("A") }
        )
      }
    }

    compose.onNodeWithTag(CollieSmartTabsTestTags.ADVANCED_RULES).assertIsDisplayed().performClick()
    compose.waitForIdle()

    // Persisted criteria keeps exceptions stripped, while the live preview attaches includedRecipients (Family).
    val storedCriteria = state.currentFolder.folderRecord.criteria
    assertNotNull(storedCriteria)
    assertTrue(storedCriteria!!.alwaysIncludeIds.isEmpty())
    assertTrue(storedCriteria.alwaysExcludeIds.isEmpty())

    compose.onNodeWithTag(CollieSmartTabsTestTags.SIMPLE_RULES).assertIsDisplayed()
    compose.onNodeWithTag(CollieRuleBuilderTestTags.itemBadge("1"), useUnmergedTree = true).assertTextEquals("Match")
    compose.onNodeWithTag(CollieRuleBuilderTestTags.itemBadge("2"), useUnmergedTree = true).assertTextEquals("Match")
    compose.onNodeWithTag(CollieRuleBuilderTestTags.itemBadge("3"), useUnmergedTree = true).assertTextEquals("Skipped")
    compose.onNodeWithTag(CollieSmartTabsTestTags.FOLDER_SAVE).assertIsEnabled()

    // Switching back to Simple rules clears criteria and keeps the previous simple draft intact.
    compose.onNodeWithTag(CollieSmartTabsTestTags.SIMPLE_RULES).performClick()
    compose.waitForIdle()

    assertNull(state.currentFolder.folderRecord.criteria)
    assertEquals(CollieGroupRuleDraft(CollieGroupRuleDraft.Choice.SMALL, maxText = "6"), state.collieGroupRuleDraft)
    compose.onNodeWithTag(CollieSmartTabsTestTags.ADVANCED_RULES).assertIsDisplayed()
  }

  @Test
  fun `empty advanced criteria disables save until a condition is added`() {
    val blank = ChatFolderRecord(id = -1L, name = "Custom")
    var state by mutableStateOf(
      ChatFoldersSettingsState(
        originalFolder = ChatFolder(blank),
        currentFolder = ChatFolder(blank.copy(criteria = CollieCriteriaSpec.empty(CriteriaDomain.CHAT))),
        collieRuleBuilderState = RuleBuilderState(CollieCriteriaSpec.empty(CriteriaDomain.CHAT)),
        collieChatFacts = listOf(bookClub, dana)
      )
    )

    compose.setContent {
      SignalTheme {
        CreateFolderScreen(
          state = state,
          focusRequester = FocusRequester(),
          isNewFolder = true,
          hasChanges = true,
          onRuleBuilderEvent = { event ->
            val reduced = RuleBuilderReducer.reduce(state.collieRuleBuilderState!!, event)
            val stripped = CollieChatFolderEvaluator.stripExceptions(reduced.spec)
            state = state.copy(
              collieRuleBuilderState = reduced.copy(spec = stripped),
              currentFolder = state.currentFolder.copy(folderRecord = state.currentFolder.folderRecord.copy(criteria = stripped))
            )
          },
          previewItemAvatar = { Text("A") }
        )
      }
    }

    compose.onNodeWithTag(CollieSmartTabsTestTags.FOLDER_SAVE).assertIsNotEnabled()

    compose.onNodeWithTag(CollieRuleBuilderTestTags.addCondition(0)).performScrollTo().performClick()
    compose.waitForIdle()

    compose.onNodeWithTag(CollieSmartTabsTestTags.FOLDER_SAVE).assertIsEnabled()
  }

  @Test
  fun `advanced rules button is hidden when criteriaRuleBuilder flag is off`() {
    every { CollieFlags.criteriaRuleBuilder } returns false
    val folder = ChatFolderRecord(id = 1L, name = "Groups", showGroupChats = true)

    compose.setContent {
      SignalTheme {
        CreateFolderScreen(
          state = ChatFoldersSettingsState(
            originalFolder = ChatFolder(folder),
            currentFolder = ChatFolder(folder),
            collieGroupRuleDraft = CollieGroupRuleDraft.from(folder)
          ),
          focusRequester = FocusRequester(),
          isNewFolder = false
        )
      }
    }

    compose.onNodeWithTag(CollieSmartTabsTestTags.ADVANCED_RULES).assertDoesNotExist()
    compose.onNodeWithText("Automatic rules").assertIsDisplayed()
  }

  @Test
  fun `chat inFolder offers name-labelled folder chips that store chatFolderId and match preview items`() {
    val workFolder = ChatFolderRecord(
      id = 2L,
      name = "Work",
      chatFolderId = ChatFolderId.generate(),
      showGroupChats = true,
      groupSizeRule = CollieGroupSizeRule(maxMembers = 6)
    )
    val allFolder = ChatFolderRecord(
      id = 1L,
      name = "All chats",
      folderType = ChatFolderRecord.FolderType.ALL
    )
    val derived = ChatFolderRecord(
      id = 3L,
      name = "Derived",
      chatFolderId = ChatFolderId.generate(),
      criteria = CollieCriteriaSpec(
        domain = CriteriaDomain.CHAT,
        matchGroups = listOf(
          MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_IN_FOLDER, CriteriaOperator.HAS_ANY, CriteriaValue.TextList(emptyList()))))
        )
      )
    )
    var state by mutableStateOf(
      ChatFoldersSettingsState(
        folders = listOf(allFolder, workFolder, derived),
        originalFolder = ChatFolder(derived),
        currentFolder = ChatFolder(derived),
        collieRuleBuilderState = RuleBuilderState(derived.criteria!!),
        collieChatFacts = listOf(bookClub, family, dana)
      )
    )

    compose.setContent {
      SignalTheme {
        CreateFolderScreen(
          state = state,
          focusRequester = FocusRequester(),
          isNewFolder = false,
          hasChanges = true,
          onRuleBuilderEvent = { event ->
            val reduced = RuleBuilderReducer.reduce(state.collieRuleBuilderState!!, event)
            val stripped = CollieChatFolderEvaluator.stripExceptions(reduced.spec)
            state = state.copy(
              collieRuleBuilderState = reduced.copy(spec = stripped),
              currentFolder = state.currentFolder.copy(folderRecord = state.currentFolder.folderRecord.copy(criteria = stripped))
            )
          },
          previewItemAvatar = { Text("A") }
        )
      }
    }

    // Renders name-labelled folder chip instead of raw comma-separated text input.
    compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(CollieRuleBuilderTestTags.condition(0, 0)))).assertDoesNotExist()
    compose.onNodeWithText("Work").performScrollTo().assertIsDisplayed().performClick()
    compose.waitForIdle()

    val storedValue = state.currentFolder.folderRecord.criteria!!.matchGroups.single().conditions.single().value
    assertEquals(CriteriaValue.TextList(listOf(workFolder.chatFolderId.toString())), storedValue)

    // Book club (6 members) matches Work and therefore matches Derived; Family (12) and Dana (DM) stay Skipped.
    compose.onNodeWithTag(CollieRuleBuilderTestTags.itemBadge("1"), useUnmergedTree = true).performScrollTo().assertTextEquals("Match")
    compose.onNodeWithTag(CollieRuleBuilderTestTags.itemBadge("2"), useUnmergedTree = true).performScrollTo().assertTextEquals("Skipped")
    compose.onNodeWithTag(CollieRuleBuilderTestTags.itemBadge("3"), useUnmergedTree = true).performScrollTo().assertTextEquals("Skipped")
  }

  @Test
  fun `chat inFolder is hidden from field picker when no other folders exist`() {
    val allFolder = ChatFolderRecord(id = 1L, name = "All chats", folderType = ChatFolderRecord.FolderType.ALL)
    val onlyFolder = ChatFolderRecord(
      id = 2L,
      name = "Solo",
      chatFolderId = ChatFolderId.generate(),
      criteria = CollieCriteriaSpec(
        domain = CriteriaDomain.CHAT,
        matchGroups = listOf(
          MatchGroup("g1", listOf(CriteriaCondition(CriteriaField.CHAT_TITLE, CriteriaOperator.CONTAINS, CriteriaValue.Text("Book"))))
        )
      )
    )
    val state = ChatFoldersSettingsState(
      folders = listOf(allFolder, onlyFolder),
      originalFolder = ChatFolder(onlyFolder),
      currentFolder = ChatFolder(onlyFolder),
      collieRuleBuilderState = RuleBuilderState(onlyFolder.criteria!!),
      collieChatFacts = listOf(bookClub)
    )

    compose.setContent {
      SignalTheme {
        CreateFolderScreen(
          state = state,
          focusRequester = FocusRequester(),
          isNewFolder = false,
          hasChanges = true,
          previewItemAvatar = { Text("A") }
        )
      }
    }

    compose.onNodeWithText("Chat name").performScrollTo().performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Folders").assertDoesNotExist()
  }
}
