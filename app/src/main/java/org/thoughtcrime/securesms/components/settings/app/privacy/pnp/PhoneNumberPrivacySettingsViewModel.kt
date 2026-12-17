/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.privacy.pnp

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.signal.appsettings.phonenumberprivacy.PhoneNumberPrivacySettingsAction
import org.signal.appsettings.phonenumberprivacy.PhoneNumberPrivacySettingsEvent
import org.signal.appsettings.phonenumberprivacy.PhoneNumberPrivacySettingsState
import org.signal.core.ui.compose.EventDrivenViewModel
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.flags.CollieFlags
import kotlin.time.Duration.Companion.seconds

/**
 * Drives [org.signal.appsettings.phonenumberprivacy.PhoneNumberPrivacySettingsScreen].
 */
class PhoneNumberPrivacySettingsViewModel(
  refreshTicks: Flow<Unit> = defaultRefreshTicks()
) : EventDrivenViewModel<PhoneNumberPrivacySettingsEvent>(TAG) {

  companion object {
    private val TAG = Log.tag(PhoneNumberPrivacySettingsViewModel::class)
    private const val CONFIRMATION_DELAY_SECONDS = 5

    /** Storage sync can change these settings from a linked device while the screen is open. */
    private fun defaultRefreshTicks(): Flow<Unit> = flow {
      while (true) {
        delay(5.seconds)
        emit(Unit)
      }
    }
  }

  private val _state = MutableStateFlow(PhoneNumberPrivacySettingsState())
  private val _actions = Channel<PhoneNumberPrivacySettingsAction>(Channel.BUFFERED)
  private var confirmationCountdown: Job? = null

  val state: StateFlow<PhoneNumberPrivacySettingsState> = _state.asStateFlow()
  val actions: Flow<PhoneNumberPrivacySettingsAction> = _actions.receiveAsFlow()

  init {
    refresh()

    refreshTicks
      .onEach { refresh() }
      .launchIn(viewModelScope)
  }

  override suspend fun processEvent(event: PhoneNumberPrivacySettingsEvent) {
    when (event) {
      PhoneNumberPrivacySettingsEvent.NavigateBackClicked -> _actions.send(PhoneNumberPrivacySettingsAction.NavigateBack)

      PhoneNumberPrivacySettingsEvent.EveryoneCanSeeMyNumberClicked -> {
        if (!CollieFlags.confirmPhoneNumberExposure) {
          PhoneNumberPrivacySettingsRepository.setPhoneNumberSharingEnabled(true)
          PhoneNumberPrivacySettingsRepository.setDiscoverableByPhoneNumber(true)
          refresh()
        } else if (!_state.value.phoneNumberSharing || !_state.value.discoverableByPhoneNumber) {
          showExposureConfirmation(PhoneNumberPrivacySettingsState.Dialog.ConfirmSharing)
        }
      }

      PhoneNumberPrivacySettingsEvent.NobodyCanSeeMyNumberClicked -> {
        PhoneNumberPrivacySettingsRepository.setPhoneNumberSharingEnabled(false)
        refresh()
      }

      PhoneNumberPrivacySettingsEvent.EveryoneCanFindMeByNumberClicked -> {
        if (!CollieFlags.confirmPhoneNumberExposure) {
          PhoneNumberPrivacySettingsRepository.setDiscoverableByPhoneNumber(true)
          refresh()
        } else if (!_state.value.discoverableByPhoneNumber) {
          showExposureConfirmation(PhoneNumberPrivacySettingsState.Dialog.ConfirmDiscoverable)
        }
      }

      PhoneNumberPrivacySettingsEvent.NobodyCanFindMeByNumberClicked -> {
        if (_state.value.phoneNumberSharing) {
          _state.update { it.copy(snackbar = PhoneNumberPrivacySettingsState.Snackbar.HideNumberFirst) }
        } else {
          _state.update { it.copy(dialog = PhoneNumberPrivacySettingsState.Dialog.ConfirmNotDiscoverable) }
        }
      }

      PhoneNumberPrivacySettingsEvent.NobodyCanFindMeByNumberConfirmed -> {
        if (_state.value.dialog != PhoneNumberPrivacySettingsState.Dialog.ConfirmNotDiscoverable) return
        _state.update { it.copy(dialog = PhoneNumberPrivacySettingsState.Dialog.None) }
        val updated = PhoneNumberPrivacySettingsRepository.tryDisableDiscoverability()
        refresh()
        if (!updated) {
          _state.update { it.copy(snackbar = PhoneNumberPrivacySettingsState.Snackbar.HideNumberFirst) }
        }
      }

      PhoneNumberPrivacySettingsEvent.SharingConfirmed -> {
        if (_state.value.dialog != PhoneNumberPrivacySettingsState.Dialog.ConfirmSharing || _state.value.confirmationSecondsRemaining != 0) return
        closeDialog()
        PhoneNumberPrivacySettingsRepository.setPhoneNumberSharingEnabled(true)
        PhoneNumberPrivacySettingsRepository.setDiscoverableByPhoneNumber(true)
        refresh()
      }

      PhoneNumberPrivacySettingsEvent.DiscoverabilityConfirmed -> {
        if (_state.value.dialog != PhoneNumberPrivacySettingsState.Dialog.ConfirmDiscoverable || _state.value.confirmationSecondsRemaining != 0) return
        closeDialog()
        PhoneNumberPrivacySettingsRepository.setDiscoverableByPhoneNumber(true)
        refresh()
      }

      PhoneNumberPrivacySettingsEvent.DialogDismissed -> closeDialog()

      PhoneNumberPrivacySettingsEvent.SnackbarDismissed -> _state.update { it.copy(snackbar = PhoneNumberPrivacySettingsState.Snackbar.None) }
    }
  }

  private fun showExposureConfirmation(dialog: PhoneNumberPrivacySettingsState.Dialog) {
    confirmationCountdown?.cancel()
    _state.update { it.copy(dialog = dialog, confirmationSecondsRemaining = CONFIRMATION_DELAY_SECONDS) }
    confirmationCountdown = viewModelScope.launch {
      for (secondsRemaining in CONFIRMATION_DELAY_SECONDS downTo 1) {
        delay(1.seconds)
        _state.update { it.copy(confirmationSecondsRemaining = secondsRemaining - 1) }
      }
    }
  }

  private fun closeDialog() {
    confirmationCountdown?.cancel()
    confirmationCountdown = null
    _state.update { it.copy(dialog = PhoneNumberPrivacySettingsState.Dialog.None, confirmationSecondsRemaining = 0) }
  }

  private fun refresh() {
    _state.update {
      it.copy(
        phoneNumberSharing = PhoneNumberPrivacySettingsRepository.isPhoneNumberSharingEnabled(),
        discoverableByPhoneNumber = PhoneNumberPrivacySettingsRepository.isDiscoverableByPhoneNumber()
      )
    }
  }
}
