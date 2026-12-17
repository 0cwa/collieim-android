/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.appsettings.home

import android.app.Application
import android.view.ContextThemeWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isLessThanOrEqualTo
import assertk.assertions.isNotEqualTo
import assertk.assertions.isTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.appsettings.R
import org.signal.appsettings.routes.AppSettingsRoute
import org.signal.core.ui.compose.LocalSplitPaneSettingsEnabled
import org.signal.core.ui.compose.Rows
import org.signal.core.ui.compose.theme.SignalTheme
import org.signal.emoji.EmojiDependenciesRule
import org.signal.core.ui.R as CoreUiR

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AppSettingsScreenTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  /** The profile row renders the name and about with Emojifier. */
  @get:Rule
  val emojiDependencies = EmojiDependenciesRule(ApplicationProvider.getApplicationContext())

  private val events = mutableListOf<AppSettingsEvent>()

  /** Everything but the [AppSettingsEvent.ScreenResumed] the screen sends as soon as it's shown. */
  private val interactionEvents: List<AppSettingsEvent>
    get() = events.filterNot { it == AppSettingsEvent.ScreenResumed }

  @Test
  fun `resuming the screen emits ScreenResumed and nothing else`() {
    setContent(createState())

    assertThat(events).containsExactly(AppSettingsEvent.ScreenResumed)
  }

  @Test
  fun `settings does not supply a Signal donation checkout row`() {
    setContent(createState())
    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_DONATE).assertDoesNotExist()
  }

  @Test
  fun `Collie opens for ordinary users without exposing internal settings`() {
    setContent(createState())

    scrollTo(AppSettingsTestTags.ROW_COLLIE)
    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_COLLIE).assertIsDisplayed().performClick()

    assertThat(interactionEvents).containsExactly(AppSettingsEvent.CollieClicked)
    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_LABS).assertDoesNotExist()
    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_INTERNAL).assertDoesNotExist()
  }

  @Test
  @Config(qualifiers = "w411dp-h1000dp")
  fun `the bold Collie row appears above the host donation content`() {
    val donationTag = "host-donation"
    setContent(
      state = createState(),
      donationContent = {
        Rows.TextRow(
          text = "Donate to Collie",
          onClick = {},
          modifier = Modifier.testTag(donationTag)
        )
      }
    )

    scrollTo(AppSettingsTestTags.ROW_COLLIE)
    val collie = composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_COLLIE).assertIsDisplayed().fetchSemanticsNode()
    val donation = composeTestRule.onNodeWithTag(donationTag).assertIsDisplayed().fetchSemanticsNode()

    assertThat(collie.boundsInRoot.bottom).isLessThanOrEqualTo(donation.boundsInRoot.top)
    val label = composeTestRule.onNodeWithText("Collie").fetchSemanticsNode().config[SemanticsProperties.Text].single()
    assertThat(label.spanStyles.any { it.start == 0 && it.end == label.length && it.item.fontWeight == FontWeight.Bold }).isTrue()
    assertThat(label.spanStyles.any { it.item.fontStyle == FontStyle.Italic }).isFalse()
  }

  @Test
  fun `main settings rows appear in the expected order`() {
    setContent(createState())

    val orderedTags = listOf(
      AppSettingsTestTags.ROW_ACCOUNT,
      AppSettingsTestTags.ROW_APPEARANCE,
      AppSettingsTestTags.ROW_NOTIFICATIONS,
      AppSettingsTestTags.ROW_CHATS,
      AppSettingsTestTags.ROW_STORIES,
      AppSettingsTestTags.ROW_PRIVACY,
      AppSettingsTestTags.ROW_BACKUPS,
      AppSettingsTestTags.ROW_DATA_AND_STORAGE,
      AppSettingsTestTags.ROW_COLLIE,
      AppSettingsTestTags.ROW_HELP
    )

    val positions = orderedTags.map { tag ->
      scrollTo(tag)
      composeTestRule.onNodeWithTag(AppSettingsTestTags.SCROLLER)
        .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() to
        composeTestRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.top
    }

    positions.zipWithNext().forEach { (prev, next) ->
      if (prev.first == next.first) {
        assertThat(prev.second).isLessThanOrEqualTo(next.second)
      } else {
        assertThat(prev.first).isLessThanOrEqualTo(next.first)
      }
    }
  }

  @Test
  fun `the backups healthy indicator is shown only when backups succeeded without failure`() {
    setContent(createState(isLastBackupSuccessful = false, backupFailureState = BackupFailureState.NONE))
    scrollTo(AppSettingsTestTags.ROW_BACKUPS)
    composeTestRule.onNodeWithTag(AppSettingsTestTags.ICON_BACKUP_HEALTHY, useUnmergedTree = true).assertDoesNotExist()
  }

  @Test
  fun `the backups healthy indicator is shown when last backup succeeded and there is no failure`() {
    setContent(createState(isLastBackupSuccessful = true, backupFailureState = BackupFailureState.NONE))
    scrollTo(AppSettingsTestTags.ROW_BACKUPS)
    composeTestRule.onNodeWithTag(AppSettingsTestTags.ICON_BACKUP_HEALTHY, useUnmergedTree = true).assertIsDisplayed()
  }

  @Test
  fun `the backups healthy indicator is hidden when there is a backup failure`() {
    setContent(createState(isLastBackupSuccessful = true, backupFailureState = BackupFailureState.COULD_NOT_COMPLETE_BACKUP))
    scrollTo(AppSettingsTestTags.ROW_BACKUPS)
    composeTestRule.onNodeWithTag(AppSettingsTestTags.ICON_BACKUP_HEALTHY, useUnmergedTree = true).assertDoesNotExist()
  }

  @Test
  fun `clicking the profile emits ProfileClicked`() {
    setContent(createState())

    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_PROFILE).performClick()

    assertThat(interactionEvents).containsExactly(AppSettingsEvent.ProfileClicked)
  }

  @Test
  fun `phone number is shown directly without reveal button when masking is disabled`() {
    setContent(createState(maskPhoneNumber = false))

    composeTestRule.onNodeWithText("+1 555-555-5555", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithTag(AppSettingsTestTags.BUTTON_PHONE_VISIBILITY).assertDoesNotExist()
  }

  @Test
  fun `phone number is hidden from semantics until the accessible reveal action is clicked`() {
    setContent(createState(maskPhoneNumber = true))

    composeTestRule.onNodeWithText("+1 555-555-5555", useUnmergedTree = true).assertDoesNotExist()
    composeTestRule.onNodeWithText("••••••••").assertIsDisplayed()
    composeTestRule.onNodeWithTag(AppSettingsTestTags.BUTTON_PHONE_VISIBILITY)
      .assertIsDisplayed()
      .performClick()

    composeTestRule.onNodeWithText("+1 555-555-5555").assertIsDisplayed()
    composeTestRule.onNodeWithTag(AppSettingsTestTags.BUTTON_PHONE_VISIBILITY).performClick()
    composeTestRule.onNodeWithText("+1 555-555-5555", useUnmergedTree = true).assertDoesNotExist()
    assertThat(interactionEvents).isEmpty()

    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_PROFILE).performClick()
    assertThat(interactionEvents).containsExactly(AppSettingsEvent.ProfileClicked)
  }

  @Test
  fun `the username link button is shown only with a username`() {
    setContent(createState(profile = profile(username = "")))

    composeTestRule.onNodeWithTag(AppSettingsTestTags.BUTTON_USERNAME_LINK).assertDoesNotExist()
  }

  @Test
  fun `clicking the username link button emits UsernameLinkClicked`() {
    setContent(createState())

    composeTestRule.onNodeWithTag(AppSettingsTestTags.BUTTON_USERNAME_LINK).performClick()

    assertThat(interactionEvents).containsExactly(AppSettingsEvent.UsernameLinkClicked)
  }

  @Test
  fun `the backup warning row is shown only with a backup failure`() {
    setContent(createState(backupFailureState = BackupFailureState.NONE))

    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_BACKUP_WARNING).assertDoesNotExist()
  }

  @Test
  fun `clicking the backup warning row emits BackupWarningClicked`() {
    setContent(createState(backupFailureState = BackupFailureState.ALREADY_REDEEMED))

    composeTestRule.onNodeWithText(string(R.string.AppSettingsScreen__couldnt_redeem_your_backups_subscription)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_BACKUP_WARNING).performClick()

    assertThat(interactionEvents).containsExactly(AppSettingsEvent.BackupWarningClicked)
  }

  @Test
  fun `stories opens from the settings home`() {
    setContent(createState())

    scrollTo(AppSettingsTestTags.ROW_STORIES)
    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_STORIES).performClick()

    assertThat(interactionEvents).containsExactly(AppSettingsEvent.StoriesClicked)
  }

  @Test
  fun `each row emits its click event`() {
    setContent(createState(showAppUpdates = true, showPayments = true, showInternalPreferences = true))

    val rows = listOf(
      AppSettingsTestTags.ROW_ACCOUNT to AppSettingsEvent.AccountClicked,
      AppSettingsTestTags.ROW_APPEARANCE to AppSettingsEvent.AppearanceClicked,
      AppSettingsTestTags.ROW_NOTIFICATIONS to AppSettingsEvent.NotificationsClicked,
      AppSettingsTestTags.ROW_CHATS to AppSettingsEvent.ChatsClicked,
      AppSettingsTestTags.ROW_STORIES to AppSettingsEvent.StoriesClicked,
      AppSettingsTestTags.ROW_PRIVACY to AppSettingsEvent.PrivacyClicked,
      AppSettingsTestTags.ROW_BACKUPS to AppSettingsEvent.BackupsClicked,
      AppSettingsTestTags.ROW_DATA_AND_STORAGE to AppSettingsEvent.DataAndStorageClicked,
      AppSettingsTestTags.ROW_COLLIE to AppSettingsEvent.CollieClicked,
      AppSettingsTestTags.ROW_HELP to AppSettingsEvent.HelpClicked,
      AppSettingsTestTags.ROW_LABS to AppSettingsEvent.LabsClicked,
      AppSettingsTestTags.ROW_INTERNAL to AppSettingsEvent.InternalClicked
    )

    rows.forEach { (tag, _) ->
      scrollTo(tag)
      composeTestRule.onNodeWithTag(tag).performClick()
    }

    assertThat(interactionEvents).containsExactly(*rows.map { it.second }.toTypedArray())
  }

  @Test
  fun `long pressing backups emits BackupsLongClicked`() {
    setContent(createState())

    scrollTo(AppSettingsTestTags.ROW_BACKUPS)
    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_BACKUPS).performTouchInput { longClick() }

    assertThat(interactionEvents).containsExactly(AppSettingsEvent.BackupsLongClicked)
  }

  @Test
  fun `normal settings rows that need registration do nothing while unregistered`() {
    setContent(createState(userUnregistered = true))

    listOf(
      AppSettingsTestTags.ROW_CHATS,
      AppSettingsTestTags.ROW_STORIES,
      AppSettingsTestTags.ROW_NOTIFICATIONS,
      AppSettingsTestTags.ROW_PRIVACY,
      AppSettingsTestTags.ROW_BACKUPS
    ).forEach { tag ->
      scrollTo(tag)
      composeTestRule.onNodeWithTag(tag).performClick()
    }

    assertThat(interactionEvents).isEmpty()
  }

  @Test
  fun `backups row stays clickable while unregistered when on-device backups are on`() {
    setContent(createState(userUnregistered = true, onDeviceBackupsEnabled = true))

    scrollTo(AppSettingsTestTags.ROW_BACKUPS)
    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_BACKUPS).performClick()

    assertThat(interactionEvents).containsExactly(AppSettingsEvent.BackupsClicked)
  }

  @Test
  fun `moved rows and network are absent from the settings home`() {
    setContent(createState(isPrimaryDevice = false, showPayments = true))

    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_LINKED_DEVICES).assertDoesNotExist()
    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_NETWORK).assertDoesNotExist()
    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_APP_UPDATES).assertDoesNotExist()
    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_PAYMENTS).assertDoesNotExist()
  }

  @Test
  fun `optional rows are hidden by default`() {
    setContent(createState())

    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_APP_UPDATES).assertDoesNotExist()
    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_PAYMENTS).assertDoesNotExist()
    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_LABS).assertDoesNotExist()
    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_INTERNAL).assertDoesNotExist()
  }

  @Test
  fun `a snackbar in state is shown and then reported as dismissed`() {
    setContent(createState(snackbar = AppSettingsState.Snackbar.CopiedDonorSubscriberId))

    composeTestRule.onNodeWithText(string(R.string.AppSettingsFragment__copied_donor_subscriber_id_to_clipboard)).assertIsDisplayed()
    composeTestRule.waitUntil(timeoutMillis = 10_000) { interactionEvents.isNotEmpty() }

    assertThat(interactionEvents).containsExactly(AppSettingsEvent.SnackbarDismissed)
  }

  @Test
  fun `with nothing open beside the screen, no row is selected`() {
    setContent(createState())

    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_PROFILE).assert(!isSelected())
    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_ACCOUNT).assert(!isSelected())
  }

  @Test
  fun `managing the profile selects the profile row rather than account`() {
    setContent(createState(), selectedRoute = AppSettingsRoute.AccountRoute.ManageProfile)

    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_PROFILE).assertIsSelected()
    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_ACCOUNT).assert(!isSelected())
  }

  @Test
  fun `the username link selects the profile row`() {
    setContent(createState(), selectedRoute = AppSettingsRoute.UsernameLinkRoute.UsernameLink)

    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_PROFILE).assertIsSelected()
  }

  @Test
  fun `other account routes select the account row`() {
    setContent(createState(), selectedRoute = AppSettingsRoute.AccountRoute.DeleteAccount)

    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_ACCOUNT).assertIsSelected()
    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_PROFILE).assert(!isSelected())
  }

  @Test
  fun `changing number selects the account row`() {
    setContent(createState(), selectedRoute = AppSettingsRoute.ChangeNumberRoute.Start)

    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_ACCOUNT).assertIsSelected()
  }

  @Test
  fun `chat folders select the chats row`() {
    setContent(createState(), selectedRoute = AppSettingsRoute.ChatFoldersRoute.ChatFolders)
    scrollTo(AppSettingsTestTags.ROW_CHATS)

    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_CHATS).assertIsSelected()
  }

  @Test
  fun `the Collie route selects the Collie row`() {
    setContent(createState(), selectedRoute = AppSettingsRoute.Collie)
    scrollTo(AppSettingsTestTags.ROW_COLLIE)

    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_COLLIE).assertIsSelected()
  }

  @Test
  fun `group privacy belongs to the Collie section`() {
    setContent(createState(), selectedRoute = AppSettingsRoute.CollieRoute.GroupPrivacy)
    scrollTo(AppSettingsTestTags.ROW_COLLIE)

    composeTestRule.onNodeWithTag(AppSettingsTestTags.ROW_COLLIE).assertIsSelected()
  }

  @Test
  @Config(qualifiers = "w800dp-h700dp")
  fun `split-pane settings sidebar uses true black chrome in Pure Black and elevated surface otherwise`() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val pureBlackContext = ContextThemeWrapper(app, CoreUiR.style.ThemeOverlay_Collie_PureBlack)

    var pureBlackContainer: Color? = null
    var pureBlackScrolled: Color? = null
    var regularDarkContainer: Color? = null
    var regularDarkScrolled: Color? = null
    var elevatedSurface1: Color? = null

    composeTestRule.setContent {
      CompositionLocalProvider(LocalSplitPaneSettingsEnabled provides true) {
        CompositionLocalProvider(LocalContext provides pureBlackContext) {
          SignalTheme(isDarkMode = true, incognitoKeyboardEnabled = false) {
            pureBlackContainer = appSettingsContainerColor()
            pureBlackScrolled = appSettingsScrolledContainerColor()
            elevatedSurface1 = SignalTheme.colors.colorSurface1
          }
        }
        CompositionLocalProvider(LocalContext provides app) {
          SignalTheme(isDarkMode = true, incognitoKeyboardEnabled = false) {
            regularDarkContainer = appSettingsContainerColor()
            regularDarkScrolled = appSettingsScrolledContainerColor()
          }
        }
      }
    }
    composeTestRule.waitForIdle()

    assertThat(pureBlackContainer).isEqualTo(Color.Black)
    assertThat(pureBlackScrolled).isEqualTo(Color.Black)
    assertThat(elevatedSurface1).isNotEqualTo(Color.Black)
    assertThat(regularDarkContainer).isEqualTo(elevatedSurface1)
    assertThat(regularDarkScrolled).isEqualTo(elevatedSurface1)
  }

  private fun setContent(
    state: AppSettingsState,
    selectedRoute: AppSettingsRoute? = null,
    donationContent: (@Composable () -> Unit)? = null
  ) {
    composeTestRule.setContent {
      AppSettingsScreen(
        state = state,
        onEvent = { events += it },
        selectedRoute = selectedRoute,
        donationContent = donationContent
      )
    }
  }

  private fun scrollTo(testTag: String) {
    composeTestRule.onNodeWithTag(AppSettingsTestTags.SCROLLER)
      .performScrollToNode(hasTestTag(testTag))
  }

  private fun string(id: Int): String = ApplicationProvider.getApplicationContext<Application>().getString(id)

  private fun profile(username: String = "miles.98"): AppSettingsState.Profile {
    return AppSettingsState.Profile(
      name = "Miles Morales",
      formattedPhoneNumber = "+1 555-555-5555",
      username = username
    )
  }

  private fun createState(
    profile: AppSettingsState.Profile = profile(),
    isPrimaryDevice: Boolean = true,
    userUnregistered: Boolean = false,
    onDeviceBackupsEnabled: Boolean = false,
    showAppUpdates: Boolean = false,
    showPayments: Boolean = false,
    showInternalPreferences: Boolean = false,
    maskPhoneNumber: Boolean = false,
    unreadPaymentsCount: Int = 0,
    backupFailureState: BackupFailureState = BackupFailureState.NONE,
    isLastBackupSuccessful: Boolean = false,
    snackbar: AppSettingsState.Snackbar = AppSettingsState.Snackbar.None
  ): AppSettingsState {
    return AppSettingsState(
      profile = profile,
      isPrimaryDevice = isPrimaryDevice,
      userUnregistered = userUnregistered,
      onDeviceBackupsEnabled = onDeviceBackupsEnabled,
      showAppUpdates = showAppUpdates,
      showPayments = showPayments,
      showInternalPreferences = showInternalPreferences,
      maskPhoneNumber = maskPhoneNumber,
      unreadPaymentsCount = unreadPaymentsCount,
      backupFailureState = backupFailureState,
      isLastBackupSuccessful = isLastBackupSuccessful,
      snackbar = snackbar
    )
  }
}
