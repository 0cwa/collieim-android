/*
 * Copyright 2026 0cwa
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.translation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Rect
import android.view.View
import android.view.ViewTreeObserver
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.signal.core.models.recipients.RecipientId

/** Owns translation only for the rows currently visible in this conversation. */
internal class InlineTranslationRows(
  private val recycler: RecyclerView,
  private val owner: LifecycleOwner,
  recipientId: RecipientId,
  private val threadId: Long,
  private val foregroundHost: () -> Boolean
) : DefaultLifecycleObserver, ViewTreeObserver.OnPreDrawListener, ViewTreeObserver.OnWindowFocusChangeListener {
  private val context = recycler.context.applicationContext
  private val identity = CollieglotIdentity(context)
  private val settings = InlineTranslationPreferences(context, recipientId)
  private val scope = owner.lifecycleScope
  private val rows = LinkedHashMap<View, Row>()
  private val visibleRect = Rect()
  private val requestLock = Mutex()
  private var session: InlineTranslationSession? = null
  private var attemptedSession = false
  private var resumed = false

  @Volatile
  private var permitted = false

  private val preferencesListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
    if (key == settings.key || key == null) {
      reset()
      recycler.invalidate()
    }
  }

  private val packageListener = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      if (intent.data?.schemeSpecificPart != CollieglotIdentity.PACKAGE) return
      reset()
      recycler.invalidate()
    }
  }

  init {
    owner.lifecycle.addObserver(this)
  }

  fun bind(view: View, text: TextView, record: MessageRecord) {
    val message = InlineTranslationMessage.from(record)?.takeIf { it.threadId == threadId }
    if (rows[view]?.message == message) return
    unbind(view)
    if (message != null) rows[view] = Row(view, text, message)
  }

  fun unbind(view: View) {
    rows.remove(view)?.clear()
  }

  override fun onResume(owner: LifecycleOwner) {
    if (!CollieglotIdentity.configured) return
    resumed = true
    settings.preferences.registerOnSharedPreferenceChangeListener(preferencesListener)
    ContextCompat.registerReceiver(
      context,
      packageListener,
      IntentFilter().apply {
        addAction(Intent.ACTION_PACKAGE_ADDED)
        addAction(Intent.ACTION_PACKAGE_CHANGED)
        addAction(Intent.ACTION_PACKAGE_REMOVED)
        addAction(Intent.ACTION_PACKAGE_REPLACED)
        addDataScheme("package")
      },
      ContextCompat.RECEIVER_EXPORTED
    )
    recycler.viewTreeObserver.addOnPreDrawListener(this)
    recycler.viewTreeObserver.addOnWindowFocusChangeListener(this)
    recycler.invalidate()
  }

  override fun onPause(owner: LifecycleOwner) {
    if (!resumed) return
    resumed = false
    permitted = false
    settings.preferences.unregisterOnSharedPreferenceChangeListener(preferencesListener)
    context.unregisterReceiver(packageListener)
    recycler.viewTreeObserver.removeOnPreDrawListener(this)
    recycler.viewTreeObserver.removeOnWindowFocusChangeListener(this)
    reset()
  }

  override fun onDestroy(owner: LifecycleOwner) {
    reset()
    rows.clear()
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    if (!hasFocus) reset() else recycler.invalidate()
  }

  override fun onPreDraw(): Boolean {
    val direction = settings.read()
    val canTranslate = resumed && direction != null && recycler.hasWindowFocus() && foregroundHost()
    if (permitted && !canTranslate) reset()
    permitted = canTranslate
    if (direction != null && canTranslate) {
      for (row in rows.values) {
        if (row.isOnScreen()) row.show(direction) else row.clear()
      }
    }
    return true
  }

  private fun reset() {
    permitted = false
    for (row in rows.values) row.clear()
    val old = session
    session = null
    attemptedSession = false
    if (old != null) {
      old.retire()
      // Closing goes through an already-retired local gate even if the view is destroyed now.
      scope.launch(start = CoroutineStart.UNDISPATCHED) { old.close() }
    }
  }

  private suspend fun getSession(): InlineTranslationSession? {
    session?.let { return it.takeIf(InlineTranslationSession::isCurrent) }
    if (attemptedSession || !permitted) return null
    val endpoint = withContext(Dispatchers.IO) { identity.service() }
    if (!permitted || endpoint == null) {
      attemptedSession = true
      return null
    }

    val candidate = InlineTranslationSession(context, identity, endpoint) { invalidated, refresh ->
      if (session === invalidated) {
        reset()
        attemptedSession = !refresh
        recycler.invalidate()
      }
    }
    session = candidate
    attemptedSession = true
    if (candidate.open() && session === candidate && permitted) return candidate
    candidate.close()
    if (session === candidate) session = null
    return null
  }

  private inner class Row(val view: View, val output: TextView, val message: InlineTranslationMessage) {
    private var job: Job? = null
    private var attempted = false

    @Volatile
    private var visible = false

    fun show(direction: TranslationDirection) {
      visible = true
      if (attempted) return
      attempted = true
      job = scope.launch {
        requestLock.withLock {
          if (!mayRender(direction)) return@withLock
          val remote = getSession() ?: return@withLock
          val translated = remote.translate(
            direction,
            message.body,
            maySend = { canSend(direction) && message.isCurrentInDatabase() && canSend(direction) },
            stillVisible = { mayRender(direction) }
          ) ?: return@withLock

          val current = remote.revalidate(direction) && withContext(Dispatchers.IO) { message.isCurrentInDatabase() }
          if (current && mayRender(direction) && session === remote && remote.isCurrent()) {
            output.text = context.getString(R.string.InlineTranslation__translated_message, translated)
            output.isVisible = true
          }
        }
      }
    }

    fun clear() {
      visible = false
      job?.cancel()
      job = null
      attempted = false
      if (output.isVisible) {
        output.isVisible = false
        output.text = null
      }
    }

    fun isOnScreen(): Boolean = view.isAttachedToWindow && view.isShown && view.getGlobalVisibleRect(visibleRect) && !visibleRect.isEmpty

    private fun mayRender(direction: TranslationDirection): Boolean = canSend(direction) && recycler.hasWindowFocus() && foregroundHost() && isOnScreen()

    private fun canSend(direction: TranslationDirection): Boolean = visible && permitted && settings.read() == direction
  }
}

internal data class InlineTranslationMessage(val id: Long, val threadId: Long, val revision: Long, val body: String) {
  fun isCurrentInDatabase(): Boolean {
    val current = SignalDatabase.messages.getMessageRecordOrNull(id) ?: return false
    return from(current) == this && SignalDatabase.mentions.getMentionsForMessage(id).isEmpty()
  }

  companion object {
    fun from(record: MessageRecord): InlineTranslationMessage? {
      if (record !is MmsMessageRecord ||
        !record.isPush || !record.isSecure || record.isOutgoing || record.isUpdate ||
        record.isRemoteDelete || record.expiresIn != 0L || record.expireStarted != 0L || record.isViewOnce ||
        !record.isLatestRevision || record.isInMemoryMessageRecord || record.isMmsNotification ||
        record.slideDeck.slides.isNotEmpty() || record.quote != null || record.sharedContacts.isNotEmpty() ||
        record.linkPreviews.isNotEmpty() || record.messageRanges != null || record.parentStoryId != null ||
        record.storyType.isStory || record.giftBadge != null || record.payment != null || record.call != null || record.poll != null
      ) return null

      val body = record.body
      if (body.isNullOrBlank() || body.length > org.collie.translation.ipc.v1.TranslationContract.MAX_INPUT_UTF16 || '\uFFFC' in body) return null
      return InlineTranslationMessage(record.id, record.threadId, record.dateSent, body)
    }
  }
}
