/*
 * Copyright 2025 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.contactsupport

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.core.os.bundleOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.signal.core.ui.compose.ComposeDialogFragment
import org.signal.core.ui.viewModel

/**
 * Local-first debug log and Collie support dialog fragment.
 */
class ContactSupportDialogFragment : ComposeDialogFragment() {

  companion object {
    private const val SUBJECT = "subject"
    private const val FILTER = "filter"

    fun create(
      @StringRes subject: Int,
      @StringRes filter: Int
    ): ContactSupportDialogFragment {
      return ContactSupportDialogFragment().apply {
        arguments = bundleOf(
          SUBJECT to subject,
          FILTER to filter
        )
      }
    }
  }

  private val contactSupportViewModel: ContactSupportViewModel<Unit> by viewModel {
    ContactSupportViewModel(
      showInitially = true
    )
  }

  @Composable
  override fun DialogContent() {
    val contactSupportState by contactSupportViewModel.state.collectAsStateWithLifecycle()

    ContactSupportActionEffect(
      contactSupportState = contactSupportState
    ) {
      contactSupportViewModel.hideContactSupport()
      dismissAllowingStateLoss()
    }

    if (contactSupportState.show) {
      ContactSupportDialog(
        callbacks = object : ContactSupportCallbacks {
          override fun openDebugLog() {
            contactSupportViewModel.openDebugLog()
          }

          override fun openCollieSupport() {
            contactSupportViewModel.openCollieSupport()
          }

          override fun cancel() {
            contactSupportViewModel.cancel()
            dismissAllowingStateLoss()
          }
        }
      )
    }
  }
}
