/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.stickers.manage

import android.content.ActivityNotFoundException
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.signal.network.api.CdnApi
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.stickers.SignalStickerPackUploadTransport
import org.thoughtcrime.securesms.stickers.StickerPackCreator
import org.thoughtcrime.securesms.stickers.StillStickerPackImport
import org.thoughtcrime.securesms.util.UriUtil

@Composable
internal fun rememberStickerPackImport(): () -> Unit {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var picking by rememberSaveable { mutableStateOf(false) }
  var images by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
  var title by rememberSaveable { mutableStateOf("") }
  var author by rememberSaveable { mutableStateOf("") }
  var emoji by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
  var uploading by remember { mutableStateOf(false) }
  var failed by remember { mutableStateOf(false) }
  val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { result ->
    picking = false
    if (result.isNotEmpty()) {
      if (result.size > StickerPackCreator.MAX_STICKERS || result.any { it.scheme != "content" || !UriUtil.isValidExternalUri(context, it) }) {
        Toast.makeText(context, R.string.StickerImport_invalid_selection, Toast.LENGTH_LONG).show()
      } else {
        images = ArrayList(result.map(Uri::toString))
        emoji = ArrayList(List(images.size) { "" })
        title = ""
        author = ""
        failed = false
      }
    }
  }

  if (images.isNotEmpty()) {
    AlertDialog(
      onDismissRequest = { if (!uploading) images = arrayListOf() },
      title = { Text(stringResource(R.string.StickerImport_create)) },
      text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
          OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), enabled = !uploading, label = { Text(stringResource(R.string.StickerImport_title)) }, singleLine = true)
          OutlinedTextField(author, { author = it }, Modifier.fillMaxWidth(), enabled = !uploading, label = { Text(stringResource(R.string.StickerImport_author)) }, singleLine = true)
          emoji.forEachIndexed { index, value ->
            OutlinedTextField(
              value = value,
              onValueChange = { next -> emoji = ArrayList(emoji).apply { set(index, next) } },
              modifier = Modifier.fillMaxWidth(),
              enabled = !uploading,
              label = { Text(stringResource(R.string.StickerImport_emoji, index + 1)) },
              singleLine = true
            )
          }
          if (failed) Text(stringResource(R.string.StickerImport_failed))
          if (uploading) Text(stringResource(R.string.StickerImport_uploading))
        }
      },
      confirmButton = {
        TextButton(
          enabled = !uploading && title.isNotBlank() && author.isNotBlank() && emoji.all { it.isNotBlank() },
          onClick = {
            if (!uploading) {
              uploading = true
              failed = false
              val selected = images.zip(emoji) { image, label -> Uri.parse(image) to label.trim() }
              scope.launch {
                try {
                  StillStickerPackImport.publish(
                    title.trim(),
                    author.trim(),
                    selected,
                    context.contentResolver,
                    StickerPackCreator(),
                    SignalStickerPackUploadTransport(AppDependencies.authWebSocket, CdnApi(AppDependencies.signalRestClient))
                  )
                  images = arrayListOf()
                  Toast.makeText(context, R.string.StickerImport_created, Toast.LENGTH_LONG).show()
                } catch (e: CancellationException) {
                  throw e
                } catch (_: Exception) {
                  failed = true
                } finally {
                  uploading = false
                }
              }
            }
          }
        ) {
          Text(stringResource(R.string.StickerImport_publish))
        }
      },
      dismissButton = {
        TextButton(enabled = !uploading, onClick = { images = arrayListOf() }) {
          Text(stringResource(android.R.string.cancel))
        }
      }
    )
  }

  return {
    if (!picking && !uploading && images.isEmpty()) {
      picking = true
      try {
        picker.launch(arrayOf("image/png", "image/webp"))
      } catch (_: ActivityNotFoundException) {
        picking = false
        Toast.makeText(context, R.string.StickerImport_invalid_selection, Toast.LENGTH_LONG).show()
      }
    }
  }
}
