/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.help

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.logsubmit.SavedDebugLog
import org.thoughtcrime.securesms.util.AppSignatureUtil
import java.util.Optional

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class HelpViewModelTest {

  private val testDispatcher = StandardTestDispatcher()
  private lateinit var application: Application

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
    application = ApplicationProvider.getApplicationContext()
    mockkStatic(AppSignatureUtil::class)
    every { AppSignatureUtil.getAppSignature(any()) } returns "test-sig"
  }

  @After
  fun tearDown() {
    unmockkStatic(AppSignatureUtil::class)
    Dispatchers.resetMain()
  }

  @Test
  fun `next with includeDebugLog true exports locally and emits OpenEmailWithAttachment without remote url`() = runTest(testDispatcher) {
    val exportedUri = Uri.parse("content://im.collie.fileprovider/debug_logs/collie-debug-log-20261209-120000.txt")
    val saved = SavedDebugLog(exportedUri, "collie-debug-log-20261209-120000.txt", 1024L, "collie-debug-log-20261209-120000.txt")
    var exporterCalls = 0

    val viewModel = HelpViewModel(
      startCategoryIndex = 1,
      application = application,
      parentEventEmitter = {},
      exportDebugLog = { _, callback ->
        exporterCalls++
        callback(Optional.of(saved))
      },
      pruneStaleShareFiles = {}
    )

    viewModel.onEvent(HelpScreenEvents.ProblemTextChanged("Something went wrong while testing"))
    viewModel.onEvent(HelpScreenEvents.DebugLogsToggled(true))
    viewModel.onEvent(HelpScreenEvents.OnNextClick)
    advanceUntilIdle()

    assertEquals(1, exporterCalls)
    val effect = viewModel.sideEffect.first()
    assertTrue("Expected OpenEmailWithAttachment, got $effect", effect is HelpScreenSideEffects.OpenEmailWithAttachment)
    val emailEffect = effect as HelpScreenSideEffects.OpenEmailWithAttachment
    assertEquals(exportedUri, emailEffect.attachmentUri)
    assertEquals("collie-debug-log-20261209-120000.txt", emailEffect.displayName)
    assertTrue(emailEffect.body.contains("collie-debug-log-20261209-120000.txt"))
    assertFalse(emailEffect.body.contains("debuglogs.org"))
    assertFalse(viewModel.state.value.isSubmitting)
  }

  @Test
  fun `next with includeDebugLog false opens email without exporting debug log`() = runTest(testDispatcher) {
    var exporterCalls = 0
    val viewModel = HelpViewModel(
      startCategoryIndex = 1,
      application = application,
      parentEventEmitter = {},
      exportDebugLog = { _, callback ->
        exporterCalls++
        callback(Optional.empty())
      },
      pruneStaleShareFiles = {}
    )

    viewModel.onEvent(HelpScreenEvents.ProblemTextChanged("Need help without any debug log"))
    viewModel.onEvent(HelpScreenEvents.DebugLogsToggled(false))
    viewModel.onEvent(HelpScreenEvents.OnNextClick)
    advanceUntilIdle()

    assertEquals(0, exporterCalls)
    val effect = viewModel.sideEffect.first()
    assertTrue("Expected OpenEmail, got $effect", effect is HelpScreenSideEffects.OpenEmail)
    assertFalse(viewModel.state.value.isSubmitting)
  }

  @Test
  fun `local debug log export failure shows snackbar and clears submitting state`() = runTest(testDispatcher) {
    val viewModel = HelpViewModel(
      startCategoryIndex = 1,
      application = application,
      parentEventEmitter = {},
      exportDebugLog = { _, callback ->
        callback(Optional.empty())
      },
      pruneStaleShareFiles = {}
    )

    viewModel.onEvent(HelpScreenEvents.ProblemTextChanged("Local debug log export fails cleanly"))
    viewModel.onEvent(HelpScreenEvents.DebugLogsToggled(true))
    viewModel.onEvent(HelpScreenEvents.OnNextClick)
    advanceUntilIdle()

    val effect = viewModel.sideEffect.first()
    assertEquals(HelpScreenSideEffects.ShowSnackbar(R.string.CollieDebugLog__help_could_not_prepare_log), effect)
    assertFalse(viewModel.state.value.isSubmitting)
  }

  @Test
  fun `init prunes stale share files and onScreenResumed does not clear isSubmitting during in-flight export`() = runTest(testDispatcher) {
    var pruneCalls = 0
    var exportCalls = 0
    var pendingCallback: ((Optional<SavedDebugLog>) -> Unit)? = null

    val viewModel = HelpViewModel(
      startCategoryIndex = 1,
      application = application,
      parentEventEmitter = {},
      exportDebugLog = { _, callback ->
        exportCalls++
        pendingCallback = callback
      },
      pruneStaleShareFiles = { pruneCalls++ }
    )

    assertEquals(1, pruneCalls)

    viewModel.onEvent(HelpScreenEvents.ProblemTextChanged("Testing resume while debug log export is running"))
    viewModel.onEvent(HelpScreenEvents.DebugLogsToggled(true))
    viewModel.onEvent(HelpScreenEvents.OnNextClick)
    advanceUntilIdle()

    assertTrue(viewModel.state.value.isSubmitting)
    assertEquals(1, exportCalls)

    // Resuming mid-export must keep isSubmitting true and ignore duplicate Next clicks.
    viewModel.onScreenResumed()
    assertTrue(viewModel.state.value.isSubmitting)

    viewModel.onEvent(HelpScreenEvents.OnNextClick)
    advanceUntilIdle()
    assertEquals(1, exportCalls)

    val saved = SavedDebugLog(
      Uri.parse("content://im.collie.fileprovider/debug_logs/collie-debug-log.txt"),
      "collie-debug-log.txt",
      512L,
      "collie-debug-log.txt"
    )
    pendingCallback!!.invoke(Optional.of(saved))
    advanceUntilIdle()

    assertFalse(viewModel.state.value.isSubmitting)
  }
}
