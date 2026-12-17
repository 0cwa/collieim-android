/*
 * Copyright 2025 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.contactsupport

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Drives [ContactSupportDialog] with local-first debug log and Collie support actions.
 */
class ContactSupportViewModel<Reason>(
  val showInitially: Boolean = false
) : ViewModel(), ContactSupportCallbacks {

  private val store: MutableStateFlow<ContactSupportState<Reason>> = MutableStateFlow(ContactSupportState(show = showInitially))

  val state: StateFlow<ContactSupportState<Reason>> = store.asStateFlow()

  fun showContactSupport(reason: Reason? = null) {
    store.update { it.copy(show = true, reason = reason, pendingAction = null) }
  }

  fun hideContactSupport() {
    store.update { ContactSupportState() }
  }

  override fun openDebugLog() {
    store.update { ContactSupportState(show = false, pendingAction = ContactSupportAction.OPEN_DEBUG_LOG, reason = it.reason) }
  }

  override fun openCollieSupport() {
    store.update { ContactSupportState(show = false, pendingAction = ContactSupportAction.OPEN_SUPPORT, reason = it.reason) }
  }

  override fun cancel() {
    hideContactSupport()
  }

  enum class ContactSupportAction {
    OPEN_DEBUG_LOG,
    OPEN_SUPPORT
  }

  data class ContactSupportState<Reason>(
    val show: Boolean = false,
    val pendingAction: ContactSupportAction? = null,
    val reason: Reason? = null
  )
}
