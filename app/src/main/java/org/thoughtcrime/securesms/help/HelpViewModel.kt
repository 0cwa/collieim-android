/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.help

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.application
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.signal.appsettings.routes.AppSettingsNavigationEvent
import org.signal.appsettings.routes.navigateBack
import org.signal.core.util.ResourceUtil
import org.signal.core.util.concurrent.SignalExecutors
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.logsubmit.CollieDebugLogSupport
import org.thoughtcrime.securesms.logsubmit.SavedDebugLog
import org.thoughtcrime.securesms.logsubmit.SubmitDebugLogRepository
import org.thoughtcrime.securesms.util.SupportEmailUtil
import java.util.Optional
import java.util.concurrent.atomic.AtomicBoolean

class HelpViewModel(
  startCategoryIndex: Int,
  application: Application,
  private val parentEventEmitter: (AppSettingsNavigationEvent) -> Unit,
  private val exportDebugLog: (Long, (Optional<SavedDebugLog>) -> Unit) -> Unit = { untilTime, callback ->
    SubmitDebugLogRepository().exportLogForSharing(untilTime, callback)
  },
  private val pruneStaleShareFiles: () -> Unit = {
    SignalExecutors.BOUNDED.execute { CollieDebugLogSupport.pruneStaleShareFiles(application) }
  }
) : AndroidViewModel(application) {

  private val internalState = MutableStateFlow(
    HelpScreenState(
      categoryIndex = startCategoryIndex
    )
  )
  val state = internalState.asStateFlow()

  private val internalSideEffect = Channel<HelpScreenSideEffects>(Channel.BUFFERED)
  val sideEffect = internalSideEffect.receiveAsFlow()

  private val exportInFlight = AtomicBoolean(false)

  init {
    pruneStaleShareFiles()
  }

  fun onEvent(event: HelpScreenEvents) {
    when (event) {
      is HelpScreenEvents.ProblemTextChanged -> onProblemChanged(event.text)
      is HelpScreenEvents.CategorySelected -> onCategorySelected(event.index)
      is HelpScreenEvents.FeelingSelected -> onFeelingSelected(event.feeling)
      is HelpScreenEvents.DebugLogsToggled -> onDebugLogsToggled(event.toggle)
      is HelpScreenEvents.OnNextClick -> onNextClick()
      HelpScreenEvents.NavigationClick -> parentEventEmitter.navigateBack()
      else -> error("Unhandled event: $event")
    }
  }

  fun onScreenResumed() {
    if (!exportInFlight.get()) {
      internalState.update { it.copy(isSubmitting = false) }
    }
  }

  private fun onProblemChanged(text: String) {
    internalState.update { it.copy(problemText = text) }
  }

  private fun onCategorySelected(index: Int) {
    internalState.update { it.copy(categoryIndex = index) }
  }

  private fun onFeelingSelected(feeling: Feeling) {
    internalState.update { current ->
      current.copy(selectedFeeling = if (current.selectedFeeling == feeling) null else feeling)
    }
  }

  private fun onDebugLogsToggled(include: Boolean) {
    internalState.update { it.copy(includeDebugLog = include) }
  }

  private fun onNextClick() {
    if (internalState.value.isSubmitting || exportInFlight.get()) {
      return
    }

    if (!state.value.isFormValid) {
      internalState.update { it.copy(displayValidationErrors = true) }
      viewModelScope.launch {
        if (state.value.categoryIndex <= 0) {
          internalSideEffect.send(HelpScreenSideEffects.ShakeCategory)
        }
        internalSideEffect.send(HelpScreenSideEffects.ShowSnackbar(R.string.HelpFragment__please_be_as_descriptive_as_possible))
      }
      return
    }

    viewModelScope.launch {
      if (internalState.value.includeDebugLog) {
        if (!exportInFlight.compareAndSet(false, true)) {
          return@launch
        }
        internalState.update { it.copy(isSubmitting = true) }

        exportDebugLog(System.currentTimeMillis()) { optionalSaved ->
          if (optionalSaved.isPresent) {
            dispatchEmail(savedDebugLog = optionalSaved.get())
          } else {
            exportInFlight.set(false)
            viewModelScope.launch {
              internalSideEffect.send(HelpScreenSideEffects.ShowSnackbar(R.string.CollieDebugLog__help_could_not_prepare_log))
              internalState.update { it.copy(isSubmitting = false) }
            }
          }
        }
      } else {
        dispatchEmail(savedDebugLog = null)
      }
    }
  }

  private fun dispatchEmail(savedDebugLog: SavedDebugLog?) {
    val context = application
    val state = internalState.value
    val englishCategories: Array<String> = ResourceUtil.getEnglishResources(context)
      .getStringArray(R.array.HelpFragment__categories_6)
    val categoryLabel = englishCategories.getOrElse(state.categoryIndex) { "" }

    val suffix = buildString {
      if (savedDebugLog != null) {
        append("\n")
        append(context.getString(R.string.CollieDebugLog__help_email_debug_log_attached, savedDebugLog.displayName))
      }
      state.selectedFeeling?.let { feeling ->
        append("\n\n")
        append(feeling.emojiCode)
        append("\n")
        append(context.getString(feeling.labelRes))
      }
    }

    val subject = context.getString(R.string.HelpFragment__signal_android_support_request)
    val body = SupportEmailUtil.generateSupportEmailBody(
      context,
      R.string.HelpFragment__signal_android_support_request,
      " - $categoryLabel",
      "${state.problemText}\n\n",
      suffix
    )

    viewModelScope.launch {
      try {
        if (savedDebugLog != null) {
          internalSideEffect.send(
            HelpScreenSideEffects.OpenEmailWithAttachment(
              subject = subject,
              body = body,
              attachmentUri = savedDebugLog.uri,
              displayName = savedDebugLog.displayName
            )
          )
        } else {
          internalSideEffect.send(HelpScreenSideEffects.OpenEmail(subject = subject, body = body))
        }
      } finally {
        exportInFlight.set(false)
        internalState.update { it.copy(isSubmitting = false) }
      }
    }
  }
}
