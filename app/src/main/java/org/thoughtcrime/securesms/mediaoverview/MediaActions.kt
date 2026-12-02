/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.mediaoverview

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.schedulers.Schedulers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.signal.core.util.logging.Log
import org.signal.mediaoverview.MediaOverviewAction
import org.thoughtcrime.securesms.R
import org.signal.core.models.database.AttachmentId
import org.thoughtcrime.securesms.attachments.AttachmentSaver
import org.thoughtcrime.securesms.database.AttachmentTable
import org.thoughtcrime.securesms.database.MediaTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.mms.PartAuthority
import org.thoughtcrime.securesms.sharing.v2.ShareActivity

internal object MediaActions {
  private val TAG = Log.tag(MediaActions::class.java)

  @JvmStatic
  fun handleShareSelectedMedia(fragment: Fragment, records: Collection<MediaTable.MediaRecord>, onShared: Runnable): Completable {
    val activity = fragment.activity ?: return Completable.complete()
    val owner = fragment.viewLifecycleOwnerLiveData.value ?: return Completable.complete()
    val selectedCount = records.size
    val ids = records.mapNotNull { it.attachment?.attachmentId }.distinct()
    return Single.fromCallable {
      getShareableMedia(ids)
    }
      .subscribeOn(Schedulers.io())
      .observeOn(AndroidSchedulers.mainThread())
      .doOnSuccess { media -> launchShareSelectedMedia(activity, media, selectedCount, owner, onShared::run) }
      .ignoreElement()
  }

  /** Rechecks each message and attachment immediately before issuing an external read grant. */
  fun getShareableMedia(ids: Collection<AttachmentId>): List<MediaOverviewAction.SaveableMedia> {
    return SignalDatabase.media.getShareableAttachmentRecords(ids).mapNotNull { record ->
      val attachment = record.attachment ?: return@mapNotNull null
      val uri = attachment.uri ?: return@mapNotNull null
      val contentType = record.contentType ?: return@mapNotNull null
      val message = SignalDatabase.messages.getMessageRecordOrNull(record.messageId) ?: return@mapNotNull null
      if (attachment.transferState != AttachmentTable.TRANSFER_PROGRESS_DONE || !attachment.hasData || message.isViewOnce || message.expiresIn != 0L) return@mapNotNull null
      MediaOverviewAction.SaveableMedia(uri = uri, contentType = contentType, date = record.date, fileName = attachment.fileName)
    }
  }

  fun launchShareSelectedMedia(
    activity: FragmentActivity,
    media: List<MediaOverviewAction.SaveableMedia>,
    selectedCount: Int,
    owner: LifecycleOwner = activity,
    onShared: () -> Unit = {}
  ) {
    if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
    owner.lifecycleScope.launch {
      showShareSelection(activity, owner, recheckShareSelection(media), selectedCount, onShared)
    }
  }

  private suspend fun recheckShareSelection(media: List<MediaOverviewAction.SaveableMedia>): List<MediaOverviewAction.SaveableMedia> {
    if (media.isEmpty()) return emptyList()
    return withContext(Dispatchers.IO) {
      getShareableMedia(media.map { PartAuthority.requireAttachmentId(it.uri) })
    }
  }

  private fun showShareSelection(
    activity: FragmentActivity,
    owner: LifecycleOwner,
    media: List<MediaOverviewAction.SaveableMedia>,
    selectedCount: Int,
    onShared: () -> Unit
  ) {
    if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
    when {
      media.isEmpty() -> {
        MaterialAlertDialogBuilder(activity)
          .setMessage(R.string.StorageShare_no_selected_items_can_be_shared)
          .setPositiveButton(android.R.string.ok, null)
          .show()
      }
      media.size < selectedCount -> {
        MaterialAlertDialogBuilder(activity)
          .setMessage(activity.getString(R.string.StorageShare_some_selected_items_can_be_shared, media.size, selectedCount))
          .setNegativeButton(android.R.string.cancel, null)
          .setPositiveButton(R.string.StorageShare_share) { _, _ ->
            owner.lifecycleScope.launch {
              val eligible = recheckShareSelection(media)
              if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch
              if (eligible.size != media.size) {
                showShareSelection(activity, owner, eligible, selectedCount, onShared)
              } else if (startShareChooser(activity, eligible)) {
                onShared()
              }
            }
          }
          .show()
      }
      startShareChooser(activity, media) -> onShared()
    }
  }

  private fun startShareChooser(activity: Activity, media: List<MediaOverviewAction.SaveableMedia>): Boolean {
    val streams = media.map { PartAuthority.getAttachmentPublicUri(it.uri) }
    val mimeTypes = media.map { Intent.normalizeMimeType(it.contentType) ?: "*/*" }.distinct()
    val mimeType = mimeTypes.singleOrNull() ?: "*/*"
    val sendIntent = if (streams.size == 1) {
      Intent(Intent.ACTION_SEND).setType(mimeType).putExtra(Intent.EXTRA_STREAM, streams.single())
    } else {
      Intent(Intent.ACTION_SEND_MULTIPLE).setType(mimeType).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(streams))
    }.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    sendIntent.clipData = ClipData.newUri(activity.contentResolver, "attachments", streams.first()).also { clipData ->
      streams.drop(1).forEach { clipData.addItem(ClipData.Item(it)) }
    }

    val chooser = Intent.createChooser(sendIntent, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    if (Build.VERSION.SDK_INT < 34) {
      chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(activity, ShareActivity::class.java)))
    }
    return try {
      activity.startActivity(chooser)
      true
    } catch (e: ActivityNotFoundException) {
      Log.w(TAG, "No activity found to share selected media", e)
      Toast.makeText(activity, R.string.MediaPreviewActivity_cant_find_an_app_able_to_share_this_media, Toast.LENGTH_LONG).show()
      false
    }
  }

  @JvmStatic
  fun canOfferAttachmentRemoval(record: MediaTable.MediaRecord): Boolean {
    val attachment = record.attachment ?: return false
    return CollieFlags.attachmentRemoval && record.linkPreviewJson == null &&
      attachment.hasData && attachment.transferState == AttachmentTable.TRANSFER_PROGRESS_DONE
  }

  @JvmStatic
  fun handleSaveMedia(fragment: Fragment, mediaRecords: Collection<MediaTable.MediaRecord>): Completable {
    return AttachmentSaver(fragment).saveAttachmentsRx(mediaRecords)
  }

  @JvmStatic
  fun handleDeleteMedia(fragment: Fragment, mediaRecords: Collection<MediaTable.MediaRecord>) {
    val recordCount = mediaRecords.size
    val res = fragment.resources
    val confirmTitle = res.getQuantityString(R.plurals.MediaOverviewActivity_Media_delete_confirm_title, recordCount, recordCount)
    val confirmMessage = res.getQuantityString(R.plurals.MediaOverviewActivity_Media_delete_confirm_message, recordCount, recordCount)

    MaterialAlertDialogBuilder(fragment.requireContext())
      .setTitle(confirmTitle)
      .setMessage(confirmMessage)
      .setCancelable(true)
      .setPositiveButton(R.string.delete) { _, _ ->
        val viewModel = ViewModelProvider(fragment)[MediaDeleteProgressViewModel::class.java]
        if (viewModel.start(mediaRecords)) {
          MediaDeleteProgressDialogFragment.show(fragment)
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  @JvmStatic
  @JvmOverloads
  fun handleRemoveAttachments(fragment: Fragment, mediaRecords: Collection<MediaTable.MediaRecord>, onStarted: Runnable? = null) {
    if (!CollieFlags.attachmentRemoval) return

    // Bind confirmation to this selection, even if the gallery refreshes while the dialog is open.
    val snapshot = mediaRecords.toList()
    if (snapshot.isEmpty()) return

    MaterialAlertDialogBuilder(fragment.requireContext())
      .setTitle(R.string.CollieAttachmentRemoval_confirm)
      .setMessage(fragment.resources.getQuantityString(R.plurals.CollieAttachmentRemoval_confirmation, snapshot.size, snapshot.size))
      .setPositiveButton(R.string.CollieAttachmentRemoval_remove) { _, _ ->
        val viewModel = ViewModelProvider(fragment)[MediaDeleteProgressViewModel::class.java]
        if (viewModel.start(snapshot, MediaDeleteProgressViewModel.Operation.REMOVE_ATTACHMENTS)) {
          onStarted?.run()
          MediaDeleteProgressDialogFragment.show(fragment)
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }
}
