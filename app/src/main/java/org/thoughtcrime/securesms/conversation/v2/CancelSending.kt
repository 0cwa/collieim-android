/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.signal.core.util.concurrent.SignalDispatchers
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.conversation.mutiselect.MultiselectPart
import org.thoughtcrime.securesms.database.DatabaseObserver
import org.thoughtcrime.securesms.database.SendCancellation
import org.thoughtcrime.securesms.database.SendCancellation.Outcome
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.dependencies.AppDependencies

/** Text and attachments may be selected separately but belong to the same outgoing revision. */
internal fun cancelSendingTarget(parts: Set<MultiselectPart>): MessageRecord? {
  val record = parts.firstOrNull()?.getMessageRecord() ?: return null
  return record.takeIf { SendCancellation.eligible(it) && parts.all { part -> part.getMessageRecord().id == record.id } }
}

internal fun ConversationFragment.cancelSending(record: MessageRecord, onCanceled: () -> Unit) {
  if (!SendCancellation.eligible(record)) return
  val scope = viewLifecycleOwner.lifecycleScope
  scope.launch {
    val result = withContext(SignalDispatchers.IO) { SendCancellation.cancel(record) }
    if (result == Outcome.CANCELED) {
      onCanceled()
      val text = if (record.isEditMessage) R.string.CancelSending__edit_canceled else R.string.CancelSending__canceled
      Snackbar.make(requireView(), text, Snackbar.LENGTH_LONG).show()
      return@launch
    }

    fun message(outcome: Outcome): String = getString(
      when (outcome) {
        Outcome.RECEIVED -> if (record.isEditMessage) R.string.CancelSending__edit_received else R.string.CancelSending__received
        Outcome.SOME_RECIPIENTS -> R.string.CancelSending__partial
        Outcome.UNCERTAIN -> R.string.CancelSending__uncertain
        else -> R.string.CancelSending__changed
      }
    )

    val dialog = MaterialAlertDialogBuilder(requireContext())
      .setMessage(message(result))
      .setPositiveButton(android.R.string.ok, null)
      .show()

    if (result == Outcome.UNCERTAIN || result == Outcome.SOME_RECIPIENTS) {
      // If the request finishes while the dialog is open, replace the uncertainty with its real outcome.
      fun refresh() = scope.launch {
        val confirmation = withContext(SignalDispatchers.IO) { SendCancellation.confirmation(record.id) }
        if (confirmation != null && dialog.isShowing) dialog.setMessage(message(confirmation))
      }
      val observer = DatabaseObserver.MessageObserver { if (it.id == record.id) refresh() }
      AppDependencies.databaseObserver.registerMessageUpdateObserver(observer)
      try {
        refresh()
        dialog.setOnDismissListener { cancel() }
        awaitCancellation()
      } finally {
        AppDependencies.databaseObserver.unregisterObserver(observer)
        dialog.dismiss()
      }
    }
  }
}
