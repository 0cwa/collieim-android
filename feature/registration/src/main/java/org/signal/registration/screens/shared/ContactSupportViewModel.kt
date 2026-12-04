package org.signal.registration.screens.shared

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.signal.core.ui.compose.EventDrivenViewModel
import org.signal.core.util.logging.Log
import org.signal.registration.ContactSupportController

/**
 * Intended to be used to drive [ContactSupportDialog]
 */
class ContactSupportViewModel(
  private val controller: ContactSupportController
) : EventDrivenViewModel<ContactSupportEvents>(TAG, shouldLogEvents = true) {

  companion object {
    private val TAG = Log.tag(ContactSupportViewModel::class)
  }

  private val _state = MutableStateFlow(ContactSupportState())
  val state: StateFlow<ContactSupportState> = _state.asStateFlow()

  override suspend fun processEvent(event: ContactSupportEvents) {
    when (event) {
      is ContactSupportEvents.SubmitWithDebugLog -> Unit
      is ContactSupportEvents.SubmitWithoutDebugLog -> _state.value = ContactSupportState(sendEmail = true)
      is ContactSupportEvents.Cancel -> _state.value = ContactSupportState()
    }
  }

}
