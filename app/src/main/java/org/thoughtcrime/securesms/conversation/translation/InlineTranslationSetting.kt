/*
 * Copyright 2026 0cwa
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.translation

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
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
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val identity = remember(context) { CollieglotIdentity(context) }
  if (!CollieglotIdentity.configured) return

  val settings = remember(context, recipientId) { InlineTranslationPreferences(context, recipientId) }
  var selected by remember(settings) { mutableStateOf(settings.read()) }
  var showDialog by remember { mutableStateOf(false) }
  var refresh by remember { mutableIntStateOf(0) }
  var choices by remember { mutableStateOf<ProviderChoices?>(null) }
  val scope = rememberCoroutineScope()
  val onboarding = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh++ }
  val off = stringResource(R.string.InlineTranslation__off)
  val locale = context.resources.configuration.locales[0]

  Rows.TextRow(
    text = stringResource(R.string.InlineTranslation__title).asCollieSettingTitle(),
    label = AnnotatedString(selected?.label(locale) ?: off),
    onClick = {
      choices = null
      showDialog = true
    }
  )
  if (!showDialog) return

  LaunchedEffect(identity, lifecycle, refresh) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      choices = null
      choices = identity.loadChoices(context)
    }
  }

  fun select(direction: TranslationDirection?) {
    settings.write(direction)
    selected = direction
    showDialog = false
  }

  AlertDialog(
    onDismissRequest = { showDialog = false },
    title = { Text(stringResource(R.string.InlineTranslation__title)) },
    text = {
      Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
        Text(stringResource(R.string.InlineTranslation__explanation))
        Rows.TextRow(text = off, onClick = { select(null) })
        val snapshot = choices
        if (snapshot == null) {
          Text(stringResource(R.string.InlineTranslation__checking))
        } else {
          for (direction in snapshot.ready) {
            Rows.TextRow(text = direction.label(locale), onClick = {
              if (direction in choices?.ready.orEmpty() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) select(direction)
            })
          }
          if (snapshot.ready.isEmpty()) {
            Text(
              stringResource(
                if (snapshot.setupAvailable) R.string.InlineTranslation__no_directions else R.string.InlineTranslation__unavailable
              )
            )
          }
          if (selected?.let { it !in snapshot.ready } == true) {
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
      TextButton(onClick = { showDialog = false }) {
        Text(stringResource(android.R.string.cancel))
      }
    }
  )
}

private data class ProviderChoices(val ready: List<TranslationDirection>, val setupAvailable: Boolean)

private suspend fun CollieglotIdentity.loadChoices(context: android.content.Context): ProviderChoices {
  val (endpoint, onboarding) = withContext(Dispatchers.IO) { service() to (onboardingIntent() != null) }
  if (endpoint == null) return ProviderChoices(emptyList(), onboarding)
  return CollieglotBinding(context, endpoint).use { binding ->
    val provider = binding.open() ?: return@use ProviderChoices(emptyList(), onboarding)
    val caps = TranslationRpc.call { active ->
      if (service() != endpoint || !active()) null else provider.getCapabilities(InlineTranslationCapabilities.VERSION)
    }
    val routes = caps?.let(InlineTranslationCapabilities::parse)?.readyDirections.orEmpty()
    val canSetUp = onboarding && (routes.isNotEmpty() || caps?.statusCode in setOf(TranslationContract.STATUS_OK, TranslationContract.STATUS_GRANT_REQUIRED))
    ProviderChoices(routes.sortedWith(compareBy(TranslationDirection::source, TranslationDirection::target)), canSetUp)
  }
}

private fun TranslationDirection.label(locale: Locale): String =
  "${Locale.forLanguageTag(source).getDisplayName(locale)} → ${Locale.forLanguageTag(target).getDisplayName(locale)}"
