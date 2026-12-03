/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.account

import android.app.Application
import im.molly.unifiedpush.lifecycle.UnifiedPushAccountTransition
import im.molly.unifiedpush.lifecycle.UnifiedPushLifecycle
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.ServiceId.ACI
import org.thoughtcrime.securesms.components.settings.app.account.LinkedDeviceAccountSettingsState.OneTimeEvent
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.keyvalue.UnifiedPushValues
import org.thoughtcrime.securesms.testutil.MockSignalStoreRule

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class LinkedDeviceDeletionReadinessTest {
  @get:Rule val signalStore = MockSignalStoreRule()

  private val dispatcher = StandardTestDispatcher()
  private val push = mockk<UnifiedPushValues>(relaxed = true)

  @Before
  fun setUp() {
    Dispatchers.setMain(dispatcher)
    val aci = mockk<ACI>()
    every { aci.toString() } returns "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    every { SignalStore.account.aci } returns aci
    every { SignalStore.account.isRegistered } returns true
    every { SignalStore.account.hasAciIdentityKey() } returns true
    every { SignalStore.account.servicePassword } returns "synthetic-password"
    every { SignalStore.account.deviceId } returns 3
    every { SignalStore.unifiedpush } returns push
    every { push.enabled } returns false
    every { push.device } returns null
    every { push.pendingRelayCleanup } returns null
    every { push.hasIncompleteAccountTransition } returns false
  }

  @After
  fun tearDown() {
    UnifiedPushLifecycle.resetForTests()
    Dispatchers.resetMain()
  }

  @Test
  fun coherentLinkedDeviceWithoutUnifiedPushCanDelete() = runTest(dispatcher) {
    UnifiedPushAccountTransition.initializeFromSignalStore()
    val unlinkedDevices = mutableListOf<Int>()
    val viewModel = LinkedDeviceAccountSettingsViewModel(removeDevice = { unlinkedDevices.add(it.deviceId) })
    var state = LinkedDeviceAccountSettingsState()
    viewModel.applyEvent(state, LinkedDeviceAccountSettingsEvent.DeleteAppDataClicked) { state = it }
    assertTrue(state.showDeleteConfirmationDialog)
    viewModel.applyEvent(state, LinkedDeviceAccountSettingsEvent.DeleteConfirmed) { state = it }
    val event = state.oneTimeEvent as OneTimeEvent.WipeData
    var wiped = false
    assertTrue(viewModel.wipeData(event.target) {
      wiped = true
      true
    })
    assertTrue(wiped)
    assertEquals(listOf(3), unlinkedDevices)
  }

  @Test
  fun endpointRotationDuringUnlinkPreservesWipeButAccountTransitionRevokesIt() = runTest(dispatcher) {
    UnifiedPushAccountTransition.initializeFromSignalStore()
    val viewModel = LinkedDeviceAccountSettingsViewModel(removeDevice = {
      synchronized(UnifiedPushLifecycle.monitor) { UnifiedPushLifecycle.invalidateLocked() }
    })
    var state = LinkedDeviceAccountSettingsState()
    viewModel.applyEvent(state, LinkedDeviceAccountSettingsEvent.DeleteAppDataClicked) { state = it }
    viewModel.applyEvent(state, LinkedDeviceAccountSettingsEvent.DeleteConfirmed) { state = it }
    val event = state.oneTimeEvent as OneTimeEvent.WipeData

    UnifiedPushLifecycle.withTransitionAndGeneration(
      persistIncompleteMarker = {},
      readyAfter = { true },
      completesInvalidation = true,
      endpointOnly = true
    ) {}
    assertTrue(viewModel.wipeData(event.target) { true })

    UnifiedPushLifecycle.withTransition(persistIncompleteMarker = {}, readyAfter = { true }) {}
    assertFalse(viewModel.wipeData(event.target) { error("Stale wipe must not run") })
  }

  @Test
  fun incoherentOrTransitioningAccountCannotOpenConfirmation() = runTest(dispatcher) {
    val viewModel = LinkedDeviceAccountSettingsViewModel(removeDevice = { error("Unexpected unlink") })
    var state = LinkedDeviceAccountSettingsState()

    every { SignalStore.account.hasAciIdentityKey() } returns false
    UnifiedPushAccountTransition.initializeFromSignalStore()
    viewModel.applyEvent(state, LinkedDeviceAccountSettingsEvent.DeleteAppDataClicked) { state = it }
    assertFalse(state.showDeleteConfirmationDialog)
    assertEquals(OneTimeEvent.DeleteFailed, state.oneTimeEvent)

    every { SignalStore.account.hasAciIdentityKey() } returns true
    every { push.hasIncompleteAccountTransition } returns true
    UnifiedPushAccountTransition.initializeFromSignalStore()
    viewModel.applyEvent(state, LinkedDeviceAccountSettingsEvent.DeleteAppDataClicked) { state = it }
    assertFalse(state.showDeleteConfirmationDialog)
    assertEquals(OneTimeEvent.DeleteFailed, state.oneTimeEvent)
  }
}
