package org.signal.registration.screens.shared

sealed class ContactSupportEvents {
  data object OpenDebugLog : ContactSupportEvents()
  data object OpenCollieSupport : ContactSupportEvents()
  data object Cancel : ContactSupportEvents()
}
