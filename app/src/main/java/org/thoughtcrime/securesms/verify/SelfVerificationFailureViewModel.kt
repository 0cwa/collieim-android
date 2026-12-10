package org.thoughtcrime.securesms.verify

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Retained for compatibility with upstream structure; remote debug log upload is removed in Collie.
 */
class SelfVerificationFailureViewModel : ViewModel() {
  private val internalUiState = MutableStateFlow(VerificationUiState())
  val uiState: StateFlow<VerificationUiState> = internalUiState
}

data class VerificationUiState(
  val dismissed: Boolean = false
)
