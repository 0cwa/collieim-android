/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.stickers.manage

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bumptech.glide.load.engine.DiskCacheStrategy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.signal.glide.compose.GlideImage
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
  // Keep the prepared draft in memory. Provider URIs and grants are never saved.
  var images by remember { mutableStateOf(emptyList<StickerPackCreator.StickerInput>()) }
  var title by remember { mutableStateOf("") }
  var author by remember { mutableStateOf("") }
  var emoji by remember { mutableStateOf(emptyList<String>()) }
  var preparing by remember { mutableStateOf(false) }
  var uploading by remember { mutableStateOf(false) }
  var failed by remember { mutableStateOf(false) }
  val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { result ->
    picking = false
    if (result.isNotEmpty()) {
      if (result.size > StickerPackCreator.MAX_STICKERS || result.any { it.scheme != "content" || !UriUtil.isValidExternalUri(context, it) }) {
        Toast.makeText(context, R.string.StickerImport_invalid_selection, Toast.LENGTH_LONG).show()
      } else {
        preparing = true
        scope.launch {
          try {
            images = result.map { StillStickerPackImport.readSticker(context.contentResolver, it, "") }
            emoji = List(images.size) { "" }
            title = ""
            author = ""
            failed = false
          } catch (e: CancellationException) {
            throw e
          } catch (_: Exception) {
            Toast.makeText(context, R.string.StickerImport_invalid_selection, Toast.LENGTH_LONG).show()
          } finally {
            preparing = false
          }
        }
      }
    }
  }

  if (images.isNotEmpty()) {
    AlertDialog(
      onDismissRequest = { if (!uploading) images = emptyList() },
      title = { Text(stringResource(R.string.StickerImport_create)) },
      text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
          OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), enabled = !uploading, label = { Text(stringResource(R.string.StickerImport_title)) }, singleLine = true)
          OutlinedTextField(author, { author = it }, Modifier.fillMaxWidth(), enabled = !uploading, label = { Text(stringResource(R.string.StickerImport_author)) }, singleLine = true)
          emoji.forEachIndexed { index, value ->
            Row(
              horizontalArrangement = Arrangement.spacedBy(12.dp),
              verticalAlignment = Alignment.CenterVertically
            ) {
              GlideImage(
                model = images[index].data,
                modifier = Modifier.size(48.dp),
                contentScale = ContentScale.Fit,
                diskCacheStrategy = DiskCacheStrategy.NONE
              )
              OutlinedTextField(
                value = value,
                onValueChange = { next -> emoji = ArrayList(emoji).apply { set(index, next) } },
                modifier = Modifier.weight(1f),
                enabled = !uploading,
                label = { Text(stringResource(R.string.StickerImport_emoji, index + 1)) },
                singleLine = true
              )
            }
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
              val selected = images.zip(emoji) { image, label -> image.copy(emoji = label.trim()) }
              scope.launch {
                try {
                  StillStickerPackImport.publish(
                    title.trim(),
                    author.trim(),
                    selected,
                    StickerPackCreator(),
                    SignalStickerPackUploadTransport(AppDependencies.authWebSocket, CdnApi(AppDependencies.signalRestClient))
                  )
                  images = emptyList()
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
        TextButton(enabled = !uploading, onClick = { images = emptyList() }) {
          Text(stringResource(android.R.string.cancel))
        }
      }
    )
  }

  return {
    if (!picking && !preparing && !uploading && images.isEmpty()) {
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
