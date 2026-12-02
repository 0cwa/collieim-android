/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.account

/** The registered account and linked device that opened the delete confirmation. */
data class LinkedDeviceDeletionTarget(
  val accountId: String,
  val deviceId: Int,
  val generation: Long,
  val accountGeneration: Long = generation
) {
  override fun toString(): String = "LinkedDeviceDeletionTarget(deviceId=$deviceId, generation=$generation)"
}

data class LinkedDeviceAccountSettingsState(
  val showDeleteConfirmationDialog: Boolean = false,
  val deleting: Boolean = false,
  val deletionTarget: LinkedDeviceDeletionTarget? = null,
  val oneTimeEvent: OneTimeEvent? = null
) {
  /** One-time side effects the fragment must carry out (they need Android/fragment context). Consumed via [LinkedDeviceAccountSettingsEvent.ConsumeOneTimeEvent]. */
  sealed interface OneTimeEvent {
    data object OpenLearnMore : OneTimeEvent
    data object NavigateBack : OneTimeEvent
    data class WipeData(val target: LinkedDeviceDeletionTarget) : OneTimeEvent
    data object DeleteFailed : OneTimeEvent
  }
}
