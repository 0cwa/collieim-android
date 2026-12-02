/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.privacy

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.signal.appsettings.privacy.PassphraseDialogMode
import org.signal.appsettings.privacy.PassphraseLockPolicy
import org.signal.appsettings.privacy.PassphraseLockTrigger
import org.signal.appsettings.privacy.PrivacySettingsAction
import org.signal.appsettings.privacy.PrivacySettingsEvent
import org.signal.appsettings.privacy.PrivacySettingsState.NetworkConnectionStatus
import org.signal.appsettings.privacy.PrivacySettingsState.ProxySummary
import org.signal.appsettings.privacy.PrivacySettingsState.Snackbar
import org.signal.appsettings.routes.AppSettingsNavigationEvent
import org.signal.appsettings.routes.AppSettingsRoute
import org.thoughtcrime.securesms.testing.CoroutineDispatcherRule
import kotlin.time.Duration.Companion.days

@OptIn(ExperimentalCoroutinesApi::class)
class PrivacySettingsViewModelTest {

  private val testDispatcher = UnconfinedTestDispatcher()

  @get:Rule
  val dispatcherRule = CoroutineDispatcherRule(testDispatcher)

  private var blockUnknown = false
  private var readReceipts = false
  private var typingIndicators = false
  private var screenSecurity = false
  private val screenSecurityFlow = MutableStateFlow(false)
  private var incognitoKeyboard = false
  private var passphraseLock = false
  private val policies = mutableMapOf(
    PassphraseLockTrigger.ScreenOff to PassphraseLockPolicy(true, 300),
    PassphraseLockTrigger.AppInactivity to PassphraseLockPolicy(false, 300)
  )
  private var biometricScreenLock = false
  private var screenSecurityForced = false
  private var proxySummary: ProxySummary = ProxySummary.None
  private var hiddenContactsAvailable = false
  private val navigationEvents = mutableListOf<AppSettingsNavigationEvent>()

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
    mockkObject(PrivacySettingsRepository)

    coEvery { PrivacySettingsRepository.getBlockedCount() } returns 4
    every { PrivacySettingsRepository.isHiddenContactsAvailable() } answers { hiddenContactsAvailable }
    coEvery { PrivacySettingsRepository.getHiddenCount() } returns 7
    every { PrivacySettingsRepository.hasPhoneNumber() } returns true
    every { PrivacySettingsRepository.isBlockUnknownEnabled() } answers { blockUnknown }
    every { PrivacySettingsRepository.setBlockUnknownEnabled(any()) } answers { blockUnknown = firstArg() }
    every { PrivacySettingsRepository.isReadReceiptsEnabled() } answers { readReceipts }
    coEvery { PrivacySettingsRepository.setReadReceiptsEnabled(any()) } answers { readReceipts = firstArg() }
    every { PrivacySettingsRepository.isTypingIndicatorsEnabled() } answers { typingIndicators }
    coEvery { PrivacySettingsRepository.setTypingIndicatorsEnabled(any()) } answers { typingIndicators = firstArg() }
    every { PrivacySettingsRepository.getUniversalExpireTimer() } returns 1.days
    every { PrivacySettingsRepository.isPassphraseLockEnabled() } answers { passphraseLock }
    every { PrivacySettingsRepository.setPassphraseLockEnabled(any()) } answers { passphraseLock = firstArg() }
    every { PrivacySettingsRepository.getPassphraseLockPolicy(any()) } answers { policies.getValue(firstArg()) }
    every { PrivacySettingsRepository.setPassphraseLockTriggerEnabled(any(), any()) } answers {
      val trigger = firstArg<PassphraseLockTrigger>()
      policies[trigger] = policies.getValue(trigger).copy(enabled = secondArg())
    }
    every { PrivacySettingsRepository.setPassphraseLockTimeout(any(), any()) } answers {
      val trigger = firstArg<PassphraseLockTrigger>()
      policies[trigger] = policies.getValue(trigger).copy(timeoutSeconds = secondArg())
    }
    every { PrivacySettingsRepository.isBiometricScreenLockEnabled() } answers { biometricScreenLock }
    every { PrivacySettingsRepository.setBiometricScreenLockEnabled(any()) } answers { biometricScreenLock = firstArg() }
    every { PrivacySettingsRepository.isScreenSecurityForced() } answers { screenSecurityForced }
    every { PrivacySettingsRepository.isScreenSecurityEnabled() } answers { screenSecurity }
    every { PrivacySettingsRepository.setScreenSecurityEnabled(any()) } answers {
      screenSecurity = firstArg()
      screenSecurityFlow.value = firstArg()
    }
    every { PrivacySettingsRepository.screenSecurityEnabledFlow() } returns screenSecurityFlow
    every { PrivacySettingsRepository.isIncognitoKeyboardEnabled() } answers { incognitoKeyboard }
    every { PrivacySettingsRepository.setIncognitoKeyboardEnabled(any()) } answers { incognitoKeyboard = firstArg() }
    every { PrivacySettingsRepository.getProxySummary() } answers { proxySummary }
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
    unmockkObject(PrivacySettingsRepository)
  }

  @Test
  fun `initial state is read out of the repository`() = runTest(testDispatcher) {
    readReceipts = true

    val state = createViewModel().state.value

    assertThat(state.readReceipts).isTrue()
    assertThat(state.universalExpireTimer).isEqualTo(1.days)
    assertThat(state.hasPhoneNumber).isTrue()
    assertThat(state.screenOffLock).isEqualTo(PassphraseLockPolicy(true, 300))
    assertThat(state.appInactivityLock).isEqualTo(PassphraseLockPolicy(false, 300))
  }

  @Test
  fun `ScreenResumed loads the blocked count`() = runTest(testDispatcher) {
    val viewModel = createViewModel()

    viewModel.onEvent(PrivacySettingsEvent.ScreenResumed)

    assertThat(viewModel.state.value.blockedCount).isEqualTo(4)
  }

  @Test
  fun `ScreenResumed picks up settings changed while away`() = runTest(testDispatcher) {
    val viewModel = createViewModel()
    passphraseLock = true
    biometricScreenLock = true
    screenSecurityForced = true

    viewModel.onEvent(PrivacySettingsEvent.ScreenResumed)

    assertThat(viewModel.state.value.passphraseLock).isTrue()
    assertThat(viewModel.state.value.biometricScreenLock).isTrue()
    assertThat(viewModel.state.value.isScreenSecurityEnabled).isTrue()
  }

  @Test
  fun `toggling a setting does not navigate`() = runTest(testDispatcher) {
    val viewModel = createViewModel()

    viewModel.onEvent(PrivacySettingsEvent.ReadReceiptsToggled(true))
    viewModel.onEvent(PrivacySettingsEvent.ScreenSecurityToggled(true))

    assertThat(navigationEvents).isEmpty()
  }

  @Test
  fun `ReadReceiptsToggled stores the setting`() = runTest(testDispatcher) {
    val viewModel = createViewModel()

    viewModel.onEvent(PrivacySettingsEvent.ReadReceiptsToggled(true))

    coVerify { PrivacySettingsRepository.setReadReceiptsEnabled(true) }
    assertThat(viewModel.state.value.readReceipts).isTrue()
  }

  @Test
  fun `TypingIndicatorsToggled stores the setting`() = runTest(testDispatcher) {
    val viewModel = createViewModel()

    viewModel.onEvent(PrivacySettingsEvent.TypingIndicatorsToggled(true))

    coVerify { PrivacySettingsRepository.setTypingIndicatorsEnabled(true) }
    assertThat(viewModel.state.value.typingIndicators).isTrue()
  }

  @Test
  fun `BlockUnknownToggled keeps the restored fork setting`() = runTest(testDispatcher) {
    val viewModel = createViewModel()

    viewModel.onEvent(PrivacySettingsEvent.BlockUnknownToggled(true))

    verify { PrivacySettingsRepository.setBlockUnknownEnabled(true) }
    assertThat(viewModel.state.value.blockUnknown).isTrue()
  }

  @Test
  fun `ScreenSecurityToggled stores the setting and applies it to the window`() = runTest(testDispatcher) {
    val viewModel = createViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(PrivacySettingsEvent.ScreenSecurityToggled(true))

    assertThat(viewModel.state.value.screenSecurity).isTrue()
    assertThat(actions).containsExactly(PrivacySettingsAction.ApplyScreenSecurity(true))
  }

  @Test
  fun `screen security changed outside of the screen updates the toggle`() = runTest(testDispatcher) {
    val viewModel = createViewModel()
    assertThat(viewModel.state.value.screenSecurity).isFalse()

    screenSecurity = true
    screenSecurityFlow.value = true

    assertThat(viewModel.state.value.screenSecurity).isTrue()
  }

  @Test
  fun `IncognitoKeyboardToggled stores the setting`() = runTest(testDispatcher) {
    val viewModel = createViewModel()

    viewModel.onEvent(PrivacySettingsEvent.IncognitoKeyboardToggled(true))

    assertThat(viewModel.state.value.incognitoKeyboard).isTrue()
  }

  @Test
  fun `passphrase toggles launch native dialogs without changing the preference`() = runTest(testDispatcher) {
    val viewModel = createViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(PrivacySettingsEvent.PassphraseLockToggled(true))
    viewModel.onEvent(PrivacySettingsEvent.PassphraseLockToggled(false))

    assertThat(actions).containsExactly(
      PrivacySettingsAction.LaunchPassphraseDialog(PassphraseDialogMode.ENABLE),
      PrivacySettingsAction.LaunchPassphraseDialog(PassphraseDialogMode.DISABLE)
    )
    verify(exactly = 0) { PrivacySettingsRepository.setPassphraseLockEnabled(any()) }
  }

  @Test
  fun `successful native dialog completion changes the real passphrase preference`() = runTest(testDispatcher) {
    val viewModel = createViewModel()

    viewModel.completePassphraseLockChange(true)

    verify { PrivacySettingsRepository.setPassphraseLockEnabled(true) }
    assertThat(viewModel.state.value.passphraseLock).isTrue()
  }

  @Test
  fun `ChangePassphraseClicked launches the native change flow`() = runTest(testDispatcher) {
    val viewModel = createViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(PrivacySettingsEvent.ChangePassphraseClicked)

    assertThat(actions).containsExactly(PrivacySettingsAction.LaunchPassphraseDialog(PassphraseDialogMode.CHANGE))
  }

  @Test
  fun `changing an inactivity policy leaves the saved screen-off timeout intact`() = runTest(testDispatcher) {
    passphraseLock = true
    policies[PassphraseLockTrigger.ScreenOff] = PassphraseLockPolicy(true, Long.MAX_VALUE)
    val viewModel = createViewModel()

    viewModel.onEvent(PrivacySettingsEvent.PassphraseLockTriggerToggled(PassphraseLockTrigger.AppInactivity, true))
    viewModel.onEvent(PrivacySettingsEvent.PassphraseLockTimeoutSelected(PassphraseLockTrigger.AppInactivity, 123))

    assertThat(viewModel.state.value.screenOffLock).isEqualTo(PassphraseLockPolicy(true, Long.MAX_VALUE))
    assertThat(viewModel.state.value.appInactivityLock).isEqualTo(PassphraseLockPolicy(true, 123))
  }

  @Test
  fun `zero seconds is a valid screen-off timeout only`() = runTest(testDispatcher) {
    passphraseLock = true
    val viewModel = createViewModel()

    viewModel.onEvent(PrivacySettingsEvent.PassphraseLockTimeoutSelected(PassphraseLockTrigger.ScreenOff, 0))
    viewModel.onEvent(PrivacySettingsEvent.PassphraseLockTimeoutSelected(PassphraseLockTrigger.AppInactivity, 0))

    assertThat(viewModel.state.value.screenOffLock.timeoutSeconds).isEqualTo(0L)
    verify(exactly = 0) { PrivacySettingsRepository.setPassphraseLockTimeout(PassphraseLockTrigger.AppInactivity, 0) }
  }

  @Test
  fun `biometric enable waits for authentication before applying state`() = runTest(testDispatcher) {
    val viewModel = createViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(PrivacySettingsEvent.BiometricScreenLockToggled(true))

    assertThat(actions).containsExactly(PrivacySettingsAction.EnableBiometricScreenLock)
    verify(exactly = 0) { PrivacySettingsRepository.setBiometricScreenLockEnabled(any()) }

    viewModel.onEvent(PrivacySettingsEvent.BiometricScreenLockEnableAuthenticated)

    verify { PrivacySettingsRepository.setBiometricScreenLockEnabled(true) }
    assertThat(viewModel.state.value.biometricScreenLock).isTrue()
    assertThat(actions).containsExactly(
      PrivacySettingsAction.EnableBiometricScreenLock,
      PrivacySettingsAction.ApplyBiometricScreenLock(true)
    )
  }

  @Test
  fun `biometric disable applies immediately`() = runTest(testDispatcher) {
    biometricScreenLock = true
    val viewModel = createViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(PrivacySettingsEvent.BiometricScreenLockToggled(false))

    verify { PrivacySettingsRepository.setBiometricScreenLockEnabled(false) }
    assertThat(viewModel.state.value.biometricScreenLock).isFalse()
    assertThat(actions).containsExactly(PrivacySettingsAction.ApplyBiometricScreenLock(false))
  }

  @Test
  fun `biometric feedback is shown without changing the preference`() = runTest(testDispatcher) {
    val viewModel = createViewModel()

    viewModel.onEvent(PrivacySettingsEvent.BiometricScreenLockUnavailable)
    assertThat(viewModel.state.value.snackbar).isEqualTo(Snackbar.BiometricsUnavailable)
    verify(exactly = 0) { PrivacySettingsRepository.setBiometricScreenLockEnabled(any()) }

    viewModel.onEvent(PrivacySettingsEvent.SnackbarDismissed)
    assertThat(viewModel.state.value.snackbar).isEqualTo(Snackbar.None)

    viewModel.onEvent(PrivacySettingsEvent.BiometricEnrollmentRequired)
    assertThat(viewModel.state.value.snackbar).isEqualTo(Snackbar.BiometricEnrollmentRequired)
  }

  @Test
  fun `DeviceSecuritySettingsUnavailable tells the user`() = runTest(testDispatcher) {
    val viewModel = createViewModel()

    viewModel.onEvent(PrivacySettingsEvent.DeviceSecuritySettingsUnavailable)

    assertThat(viewModel.state.value.snackbar).isEqualTo(Snackbar.DeviceSecuritySettingsUnavailable)
  }

  @Test
  fun `NavigateBackClicked navigates back`() = runTest(testDispatcher) {
    val viewModel = createViewModel()

    viewModel.onEvent(PrivacySettingsEvent.NavigateBackClicked)

    assertThat(navigationEvents).containsExactly(AppSettingsNavigationEvent.NavigateBack())
  }

  @Test
  fun `row clicks navigate only to their valid fork routes`() = runTest(testDispatcher) {
    val viewModel = createViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(PrivacySettingsEvent.PhoneNumberClicked)
    viewModel.onEvent(PrivacySettingsEvent.BlockedClicked)
    viewModel.onEvent(PrivacySettingsEvent.DefaultTimerClicked)
    viewModel.onEvent(PrivacySettingsEvent.AdvancedClicked)

    assertThat(navigationEvents).containsExactly(
      AppSettingsNavigationEvent.NavigateToScreen(AppSettingsRoute.PrivacyRoute.PhoneNumberPrivacy),
      AppSettingsNavigationEvent.NavigateToScreen(AppSettingsRoute.PrivacyRoute.BlockedUsers),
      AppSettingsNavigationEvent.NavigateToScreen(AppSettingsRoute.PrivacyRoute.ExpiringMessages),
      AppSettingsNavigationEvent.NavigateToScreen(AppSettingsRoute.PrivacyRoute.Advanced)
    )
    assertThat(actions).isEmpty()
  }

  @Test
  fun `hidden contacts are left out while the feature is off`() = runTest(testDispatcher) {
    val viewModel = createViewModel()
    viewModel.onEvent(PrivacySettingsEvent.ScreenResumed)

    assertThat(viewModel.state.value.showHiddenContacts).isFalse()
    assertThat(viewModel.state.value.hiddenCount).isEqualTo(0)
    coVerify(exactly = 0) { PrivacySettingsRepository.getHiddenCount() }
  }

  @Test
  fun `ScreenResumed loads the hidden count while the feature is on`() = runTest(testDispatcher) {
    hiddenContactsAvailable = true
    val viewModel = createViewModel()
    viewModel.onEvent(PrivacySettingsEvent.ScreenResumed)

    assertThat(viewModel.state.value.showHiddenContacts).isTrue()
    assertThat(viewModel.state.value.hiddenCount).isEqualTo(7)
  }

  @Test
  fun `HiddenContactsClicked navigates to the hidden contacts`() = runTest(testDispatcher) {
    val viewModel = createViewModel()
    viewModel.onEvent(PrivacySettingsEvent.HiddenContactsClicked)

    assertThat(navigationEvents).containsExactly(AppSettingsNavigationEvent.NavigateToScreen(AppSettingsRoute.PrivacyRoute.HiddenContacts))
  }

  @Test
  fun `IncognitoKeyboardLearnMoreClicked opens the support article`() = runTest(testDispatcher) {
    val viewModel = createViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(PrivacySettingsEvent.IncognitoKeyboardLearnMoreClicked)

    assertThat(actions).containsExactly(PrivacySettingsAction.OpenIncognitoKeyboardLearnMore)
  }

  @Test
  fun `the proxy summary is read out of the repository and refreshed on resume`() = runTest(testDispatcher) {
    val viewModel = createViewModel()
    assertThat(viewModel.state.value.proxySummary).isEqualTo(ProxySummary.None)

    proxySummary = ProxySummary.Socks5(host = "proxy.example", port = 1080)
    viewModel.onEvent(PrivacySettingsEvent.ScreenResumed)

    assertThat(viewModel.state.value.proxySummary).isEqualTo(ProxySummary.Socks5(host = "proxy.example", port = 1080))
  }

  @Test
  fun `checking the connection asks the host to run the test and reports its progress`() = runTest(testDispatcher) {
    val viewModel = createViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(PrivacySettingsEvent.NetworkCheckConnectionClicked)
    assertThat(actions).containsExactly(PrivacySettingsAction.StartNetworkConnectionCheck)

    viewModel.onEvent(PrivacySettingsEvent.NetworkConnectionCheckStarted(throughProxy = true))
    assertThat(viewModel.state.value.networkConnectionStatus).isEqualTo(NetworkConnectionStatus.Checking(throughProxy = true))

    viewModel.onEvent(PrivacySettingsEvent.NetworkConnectionCheckFinished(succeeded = false))
    assertThat(viewModel.state.value.networkConnectionStatus).isEqualTo(NetworkConnectionStatus.Failed)
  }

  @Test
  fun `a second connection check is not started while one is running`() = runTest(testDispatcher) {
    val viewModel = createViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(PrivacySettingsEvent.NetworkConnectionCheckStarted(throughProxy = false))
    viewModel.onEvent(PrivacySettingsEvent.NetworkCheckConnectionClicked)

    assertThat(actions).isEmpty()
  }

  @Test
  fun `opening the proxy settings drops the running check and navigates to the network screen`() = runTest(testDispatcher) {
    val viewModel = createViewModel()
    val actions = collectActions(viewModel.actions)
    viewModel.onEvent(PrivacySettingsEvent.NetworkConnectionCheckStarted(throughProxy = false))

    viewModel.onEvent(PrivacySettingsEvent.NetworkProxyClicked)

    assertThat(actions).containsExactly(PrivacySettingsAction.InvalidateNetworkConnectionCheck)
    assertThat(viewModel.state.value.networkConnectionStatus).isEqualTo(NetworkConnectionStatus.NotChecked)
    assertThat(navigationEvents).containsExactly(AppSettingsNavigationEvent.NavigateToScreen(AppSettingsRoute.DataAndStorageRoute.Proxy))
  }

  @Test
  fun `an abandoned connection check returns to not checked`() = runTest(testDispatcher) {
    val viewModel = createViewModel()
    viewModel.onEvent(PrivacySettingsEvent.NetworkConnectionCheckStarted(throughProxy = false))

    viewModel.onNetworkConnectionCheckAbandoned()

    assertThat(viewModel.state.value.networkConnectionStatus).isEqualTo(NetworkConnectionStatus.NotChecked)
  }

  private fun createViewModel(): PrivacySettingsViewModel {
    return PrivacySettingsViewModel(
      parentEventEmitter = { navigationEvents += it }
    )
  }

  private fun TestScope.collectActions(actions: Flow<PrivacySettingsAction>): List<PrivacySettingsAction> {
    val collected = mutableListOf<PrivacySettingsAction>()
    backgroundScope.launch { actions.toList(collected) }
    return collected
  }
}
