package org.thoughtcrime.securesms.verify

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class SelfVerificationFailureViewModel : ViewModel() {


  private val internalUiState = MutableStateFlow(VerificationUiState())
  val uiState: StateFlow<VerificationUiState> = internalUiState

}

data class VerificationUiState(
  val showAsProgress: Boolean = false,
  val sendEmail: Boolean = false,
  val debugLogUrl: String? = null
)
