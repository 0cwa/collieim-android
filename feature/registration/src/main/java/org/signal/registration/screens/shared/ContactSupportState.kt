package org.signal.registration.screens.shared

enum class ContactSupportAction {
  OPEN_DEBUG_LOG,
  OPEN_COLLIE_SUPPORT
}

data class ContactSupportState(
  val pendingAction: ContactSupportAction? = null
)
