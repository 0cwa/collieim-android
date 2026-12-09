/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.registration.screens.shared

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.signal.registration.ContactSupportController

@OptIn(ExperimentalCoroutinesApi::class)
class ContactSupportViewModelTest {

  private val testDispatcher = StandardTestDispatcher()

  private val fakeController = object : ContactSupportController {
    override fun openDebugLog(context: Context) = Unit
    override fun openCollieSupport(context: Context) = Unit
  }

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `open debug log event sets OPEN_DEBUG_LOG pending action`() = runTest(testDispatcher) {
    val viewModel = ContactSupportViewModel(fakeController)

    viewModel.onEvent(ContactSupportEvents.OpenDebugLog)
    advanceUntilIdle()
    assertEquals(ContactSupportAction.OPEN_DEBUG_LOG, viewModel.state.value.pendingAction)

    viewModel.onEvent(ContactSupportEvents.Cancel)
    advanceUntilIdle()
    assertNull(viewModel.state.value.pendingAction)
  }

  @Test
  fun `open Collie support event sets OPEN_COLLIE_SUPPORT pending action`() = runTest(testDispatcher) {
    val viewModel = ContactSupportViewModel(fakeController)

    viewModel.onEvent(ContactSupportEvents.OpenCollieSupport)
    advanceUntilIdle()
    assertEquals(ContactSupportAction.OPEN_COLLIE_SUPPORT, viewModel.state.value.pendingAction)
  }
}
