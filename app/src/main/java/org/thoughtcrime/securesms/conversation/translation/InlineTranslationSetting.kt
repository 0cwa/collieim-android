/*
 * Copyright 2026 0cwa
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.translation

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.collie.translation.ipc.v1.TranslationContract
import org.signal.appsettings.asCollieSettingTitle
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.Rows
import org.thoughtcrime.securesms.R
import java.util.Locale

@Composable
internal fun InlineTranslationSetting(recipientId: RecipientId) {
  val context = LocalContext.current
  if (!CollieglotIdentity.configured) return

  val settings = remember(context, recipientId) { InlineTranslationPreferences(context, recipientId) }
  var selected by remember(settings) { mutableStateOf(settings.read()) }
  var showDialog by remember { mutableStateOf(false) }
  val off = stringResource(R.string.InlineTranslation__off)
  val locale = context.resources.configuration.locales[0]

  Rows.TextRow(
    text = stringResource(R.string.InlineTranslation__title).asCollieSettingTitle(),
    label = AnnotatedString(selected?.label(locale) ?: off),
    onClick = { showDialog = true }
  )
  if (!showDialog) return

  InlineTranslationPickerDialog(
    recipientId = recipientId,
    onDismiss = { showDialog = false },
    onSelected = { selected = it }
  )
}

@Composable
internal fun InlineTranslationPickerDialog(
  recipientId: RecipientId,
  onDismiss: () -> Unit,
  onSelected: (TranslationDirection?) -> Unit = {}
) {
  val context = LocalContext.current
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val identity = remember(context) { CollieglotIdentity(context) }
  if (!CollieglotIdentity.configured) return

  val settings = remember(context, recipientId) { InlineTranslationPreferences(context, recipientId) }
  var selected by remember(settings) { mutableStateOf(settings.read()) }
  var refresh by remember { mutableIntStateOf(0) }
  var choices by remember { mutableStateOf<ProviderChoices?>(null) }
  var choosingPivot by remember { mutableStateOf(false) }
  var pivotSource by remember { mutableStateOf<String?>(null) }
  val scope = rememberCoroutineScope()
  val onboarding = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh++ }
  val off = stringResource(R.string.InlineTranslation__off)
  val locale = context.resources.configuration.locales[0]

  LaunchedEffect(identity, lifecycle, refresh) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      choices = null
      choices = identity.loadChoices(context)
    }
  }

  fun select(direction: TranslationDirection?) {
    settings.write(direction)
    selected = direction
    onSelected(direction)
    onDismiss()
  }

  fun selectReady(direction: TranslationDirection) {
    if (choices?.supports(direction) == true && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) select(direction)
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.InlineTranslation__title)) },
    text = {
      val scroll = remember(choosingPivot, pivotSource) { ScrollState(0) }
      Column(Modifier.heightIn(max = 360.dp).verticalScroll(scroll)) {
        Text(stringResource(R.string.InlineTranslation__explanation))
        Rows.TextRow(text = off, onClick = { select(null) })
        val snapshot = choices
        if (snapshot == null) {
          Text(stringResource(R.string.InlineTranslation__checking))
        } else {
          if (choosingPivot) {
            val source = pivotSource
            Rows.TextRow(text = stringResource(R.string.InlineTranslation__back), onClick = {
              if (source == null) choosingPivot = false else pivotSource = null
            })
            if (source == null) {
              Text(stringResource(R.string.InlineTranslation__choose_source))
              for (tag in snapshot.pivotSources) {
                Rows.TextRow(text = languageName(tag, locale), onClick = {
                  if (tag in choices?.pivotSources.orEmpty()) pivotSource = tag
                })
              }
            } else {
              Text(stringResource(R.string.InlineTranslation__choose_target, languageName(source, locale)))
              for (target in snapshot.pivot?.pivotTargets(source).orEmpty()) {
                val direction = TranslationDirection(source, target, TranslationMode.VIA_ENGLISH)
                Rows.TextRow(text = languageName(target, locale), onClick = { selectReady(direction) })
              }
            }
          } else {
            if (snapshot.pivotSources.isNotEmpty()) {
              Rows.TextRow(text = stringResource(R.string.InlineTranslation__via_english), onClick = { choosingPivot = true })
            }
            for (direction in snapshot.ready) {
              Rows.TextRow(text = direction.label(locale), onClick = { selectReady(direction) })
            }
          }
          if (snapshot.ready.isEmpty() && snapshot.pivotSources.isEmpty()) {
            Text(
              stringResource(
                if (snapshot.setupAvailable) R.string.InlineTranslation__no_directions else R.string.InlineTranslation__unavailable
              )
            )
          }
          if (selected?.let { !snapshot.supports(it) } == true) {
            Text(stringResource(R.string.InlineTranslation__selected_unavailable))
          }
          if (snapshot.setupAvailable) {
            Rows.TextRow(
              text = stringResource(R.string.InlineTranslation__set_up),
              onClick = {
                scope.launch {
                  val intent = withContext(Dispatchers.IO) { identity.onboardingIntent() }
                  if (intent != null) {
                    binderCall { onboarding.launch(intent) }
                  } else {
                    refresh++
                  }
                }
              }
            )
          }
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) {
        Text(stringResource(android.R.string.cancel))
      }
    }
  )
}

private data class ProviderChoices(
  val ready: List<TranslationDirection>,
  val setupAvailable: Boolean,
  val pivot: InlineTranslationCapabilities? = null
) {
  val pivotSources = pivot?.pivotSources().orEmpty()

  fun supports(direction: TranslationDirection): Boolean = when (direction.mode) {
    TranslationMode.DIRECT -> direction in ready
    TranslationMode.VIA_ENGLISH -> pivot?.supports(direction) == true
  }
}

private suspend fun CollieglotIdentity.loadChoices(context: Context): ProviderChoices {
  val (endpoint, onboarding) = withContext(Dispatchers.IO) { service() to (onboardingIntent() != null) }
  if (endpoint == null) return ProviderChoices(emptyList(), onboarding)
  val caps = CollieglotBinding(context, endpoint).use { binding ->
    val provider = binding.open() ?: return@use null
    TranslationRpc.call { active ->
      if (service() != endpoint || !active()) null else provider.getCapabilities(InlineTranslationCapabilities.VERSION)
    }
  }
  val routes = caps?.let(InlineTranslationCapabilities::parse)?.readyDirections.orEmpty()
  val canSetUp = onboarding && (routes.isNotEmpty() || caps?.statusCode in setOf(TranslationContract.STATUS_OK, TranslationContract.STATUS_GRANT_REQUIRED))
  val pivot = if (caps?.statusCode == TranslationContract.STATUS_OK) {
    CollieglotBinding(context, endpoint).use { binding ->
      val provider = binding.open(TranslationMode.VIA_ENGLISH) ?: return@use null
      TranslationRpc.call { active ->
        if (service() != endpoint || !active()) null else provider.capabilities()
      }
    }
  } else null
  return ProviderChoices(routes.sortedWith(compareBy(TranslationDirection::source, TranslationDirection::target)), canSetUp, pivot)
}

@Composable
private fun TranslationDirection.label(locale: Locale): String {
  val pair = "${languageName(source, locale)} → ${languageName(target, locale)}"
  return if (mode == TranslationMode.VIA_ENGLISH) stringResource(R.string.InlineTranslation__via_english_pair, pair) else pair
}

private fun languageName(tag: String, locale: Locale): String = Locale.forLanguageTag(tag).getDisplayName(locale)
