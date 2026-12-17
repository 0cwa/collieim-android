/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.search

import android.app.Application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.main.MainListRoute
import org.thoughtcrime.securesms.main.MainToolbarMode
import org.thoughtcrime.securesms.main.MainToolbarViewModel

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class MainToolbarViewModelSearchFilterTest {

  private val testDispatcher = UnconfinedTestDispatcher()
  private lateinit var viewModel: MainToolbarViewModel

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
    viewModel = MainToolbarViewModel()
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun setSearchFilterUpdatesStateAndAuthorName() {
    val author = RecipientId.from(42)
    val filter = SearchFilter(startDate = 1_000L, endDate = 2_000L, author = author)

    viewModel.setToolbarMode(MainToolbarMode.SEARCH)
    viewModel.setSearchFilter(filter, "Alice")

    val state = viewModel.state.value
    assertEquals(filter, state.searchFilter)
    assertEquals("Alice", state.searchFilterAuthorName)
    assertTrue(state.hasActiveSearchFilter)
  }

  @Test
  fun setSearchFilterClearsAuthorNameWhenAuthorRemoved() {
    val author = RecipientId.from(42)
    viewModel.setToolbarMode(MainToolbarMode.SEARCH)
    viewModel.setSearchFilter(SearchFilter(startDate = 1_000L, author = author), "Alice")

    val dateOnly = SearchFilter(startDate = 1_000L, author = null)
    viewModel.setSearchFilter(dateOnly, "Stale Name")

    val state = viewModel.state.value
    assertEquals(dateOnly, state.searchFilter)
    assertNull(state.searchFilterAuthorName)
    assertTrue(state.hasActiveSearchFilter)
  }

  @Test
  fun exitingSearchModeClearsSearchFilterAndAuthorName() {
    val filter = SearchFilter(startDate = 1_000L, endDate = 2_000L, author = RecipientId.from(7))
    viewModel.setToolbarMode(MainToolbarMode.SEARCH)
    viewModel.setSearchFilter(filter, "Bob")

    // Re-presenting ConversationListFragment with overwriteExtraMode = false keeps search active
    viewModel.presentToolbarForConversationListFragment()
    assertEquals(MainToolbarMode.SEARCH, viewModel.state.value.mode)
    assertEquals(filter, viewModel.state.value.searchFilter)
    assertEquals("Bob", viewModel.state.value.searchFilterAuthorName)
    assertTrue(viewModel.state.value.hasActiveSearchFilter)

    // Exiting search clears filter, author name, and active flag
    viewModel.setToolbarMode(MainToolbarMode.FULL, destination = MainListRoute.Chats)
    val cleared = viewModel.state.value
    assertEquals(MainToolbarMode.FULL, cleared.mode)
    assertEquals(SearchFilter.EMPTY, cleared.searchFilter)
    assertNull(cleared.searchFilterAuthorName)
    assertFalse(cleared.hasActiveSearchFilter)
  }
}
