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
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.flags.CollieFlags
import java.util.Collections

internal data class InlineTranslationDismissKey(val id: Long, val revision: Long, val bodyHash: Int) {
  companion object {
    fun from(message: InlineTranslationMessage): InlineTranslationDismissKey =
      InlineTranslationDismissKey(message.id, message.revision, message.body.hashCode())
  }
}

/** Owns translation only for the rows currently visible in this conversation. */
internal class InlineTranslationRows(
  private val recycler: RecyclerView,
  private val owner: LifecycleOwner,
  recipientId: RecipientId,
  private val threadId: Long,
  private val foregroundHost: () -> Boolean,
  private val translateRunner: (suspend (TranslationDirection, InlineTranslationMessage, () -> Boolean, () -> Boolean) -> String?)? = null,
  private val isCurrentInDb: (InlineTranslationMessage) -> Boolean = InlineTranslationMessage::isCurrentInDatabase,
  private val isRowOnScreen: ((View) -> Boolean)? = null,
  private val readDirection: (() -> TranslationDirection?)? = null,
  private val hasWindowFocus: () -> Boolean = recycler::hasWindowFocus,
  private val isEnabled: () -> Boolean = { CollieFlags.inlineTranslation && CollieglotIdentity.configured },
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : DefaultLifecycleObserver, ViewTreeObserver.OnPreDrawListener, ViewTreeObserver.OnWindowFocusChangeListener {
  private val context = recycler.context.applicationContext
  private val identity = CollieglotIdentity(context)
  private val settings = InlineTranslationPreferences(context, recipientId)
  private val scope = owner.lifecycleScope
  private val rows: MutableMap<View, Row> = Collections.synchronizedMap(LinkedHashMap())
  private val dismissedMessages: MutableSet<InlineTranslationDismissKey> = Collections.synchronizedSet(HashSet())
  private val visibleRect = Rect()
  private val requestLock = Mutex()
  private var session: InlineTranslationSession? = null
  private var attemptedSession = false
  private var resumed = false
  private var lastDirection: TranslationDirection? = null

  @Volatile
  private var permitted = false

  private val preferencesListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
    if (key == settings.key || key == null) {
      lastDirection = activeDirection()
      reset(clearDismissals = true)
      recycler.invalidate()
    }
  }

  private val packageListener = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      if (intent.data?.schemeSpecificPart != CollieglotIdentity.PACKAGE) return
      reset(clearDismissals = true)
      recycler.invalidate()
    }
  }

  init {
    owner.lifecycle.addObserver(this)
  }

  fun bind(view: View, output: InlineTranslationRowView, record: MessageRecord) {
    val message = InlineTranslationMessage.from(record)?.takeIf { it.threadId == threadId }
    if (rows[view]?.message == message) return
    unbind(view)
    if (message != null) {
      rows[view] = Row(view, output, message)
    } else {
      output.render(InlineTranslationUiState.Hidden)
    }
  }

  fun unbind(view: View) {
    rows.remove(view)?.clear()
  }

  override fun onResume(owner: LifecycleOwner) {
    if (!isEnabled()) return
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
    reset(clearDismissals = false)
  }

  override fun onDestroy(owner: LifecycleOwner) {
    reset(clearDismissals = true)
    rows.clear()
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    if (!hasFocus) reset(clearDismissals = false) else recycler.invalidate()
  }

  override fun onPreDraw(): Boolean {
    val direction = activeDirection()
    val canTranslate = resumed && direction != null && hasWindowFocus() && foregroundHost()
    if (direction != lastDirection) {
      if (lastDirection != null) {
        reset(clearDismissals = true)
      }
      lastDirection = direction
    } else if (permitted && !canTranslate) {
      reset(clearDismissals = false)
    }
    permitted = canTranslate
    if (direction != null && canTranslate) {
      val snapshot = synchronized(rows) { rows.values.toList() }
      for (row in snapshot) {
        if (row.isOnScreen()) row.show(direction) else row.clear()
      }
    }
    return true
  }

  private fun activeDirection(): TranslationDirection? = readDirection?.invoke() ?: settings.read()

  private fun reset(clearDismissals: Boolean = false) {
    permitted = false
    if (clearDismissals) {
      dismissedMessages.clear()
    }
    val snapshot = synchronized(rows) { rows.values.toList() }
    for (row in snapshot) row.clear()
    val old = session
    session = null
    attemptedSession = false
    old?.close()
  }

  private suspend fun getSession(mode: TranslationMode): InlineTranslationSession? {
    session?.let { return it.takeIf(InlineTranslationSession::isCurrent) }
    if (attemptedSession || !permitted) return null
    val endpoint = withContext(ioDispatcher) { identity.service() }
    if (!permitted || endpoint == null) {
      attemptedSession = true
      return null
    }

    val candidate = InlineTranslationSession(context, identity, endpoint, mode) { invalidated, refresh ->
      if (session === invalidated) {
        reset(clearDismissals = false)
        attemptedSession = !refresh
        recycler.invalidate()
      }
    }
    session = candidate
    attemptedSession = true
    try {
      if (candidate.open() && session === candidate && permitted) return candidate
    } finally {
      if (!candidate.isCurrent() || session !== candidate || !permitted) {
        candidate.close()
        if (session === candidate) session = null
      }
    }
    return null
  }

  private inner class Row(val view: View, val output: InlineTranslationRowView, val message: InlineTranslationMessage) {
    private val dismissKey = InlineTranslationDismissKey.from(message)
    private var job: Job? = null
    private var attempted = false

    @Volatile
    private var visible = false

    fun show(direction: TranslationDirection, announceResult: Boolean = false) {
      if (rows[view] !== this) return
      visible = true
      if (dismissKey in dismissedMessages) {
        renderState(InlineTranslationUiState.Hidden)
        return
      }
      if (attempted) return
      attempted = true
      if (translateRunner != null || session != null || !attemptedSession) {
        renderState(InlineTranslationUiState.Pending)
      }
      job = scope.launch {
        try {
          requestLock.withLock {
            if (!mayRender(direction) || dismissKey in dismissedMessages) {
              renderState(InlineTranslationUiState.Hidden)
              return@withLock
            }

            if (translateRunner != null) {
              val translated = translateRunner.invoke(
                direction,
                message,
                { canSend(direction) },
                { mayRender(direction) }
              )
              if (translated == null) {
                showUnavailableIfStillEligible(direction, announceResult)
                return@withLock
              }
              val current = withContext(ioDispatcher) { isCurrentInDb(message) }
              if (current && mayRender(direction) && dismissKey !in dismissedMessages) {
                renderState(InlineTranslationUiState.Translated(translated), announceResult = announceResult)
              } else {
                renderState(InlineTranslationUiState.Hidden)
              }
              return@withLock
            }

            val remote = getSession(direction.mode)
            if (remote == null) {
              showUnavailableIfStillEligible(direction, announceResult)
              return@withLock
            }
            val translated = remote.translate(
              direction,
              message.body,
              isCurrentMessage = { isCurrentInDb(message) },
              maySend = { canSend(direction) },
              stillVisible = { mayRender(direction) }
            )
            if (translated == null) {
              showUnavailableIfStillEligible(direction, announceResult)
              return@withLock
            }

            val current = remote.revalidate(direction) && withContext(ioDispatcher) { isCurrentInDb(message) }
            if (current && mayRender(direction) && dismissKey !in dismissedMessages && session === remote && remote.isCurrent()) {
              renderState(InlineTranslationUiState.Translated(translated), announceResult = announceResult)
            } else {
              showUnavailableIfStillEligible(direction, announceResult)
            }
          }
        } catch (e: CancellationException) {
          throw e
        }
      }
    }

    fun clear() {
      visible = false
      job?.cancel()
      job = null
      attempted = false
      val bound = rows[view]
      if (bound == null || bound === this) {
        output.render(InlineTranslationUiState.Hidden)
      }
    }

    fun isOnScreen(): Boolean = isRowOnScreen?.invoke(view)
      ?: (view.isAttachedToWindow && view.isShown && view.getGlobalVisibleRect(visibleRect) && !visibleRect.isEmpty)

    private fun dismiss() {
      if (rows[view] !== this) return
      dismissedMessages.add(dismissKey)
      clear()
    }

    private fun retry() {
      if (rows[view] !== this) return
      dismissedMessages.remove(dismissKey)
      val existing = session
      if (existing != null && !existing.isCurrent()) {
        session = null
        existing.close()
      }
      attemptedSession = false
      job?.cancel()
      job = null
      attempted = false
      val direction = activeDirection()
      if (direction != null && permitted && isOnScreen()) {
        show(direction, announceResult = true)
      } else {
        recycler.invalidate()
      }
    }

    private suspend fun showUnavailableIfStillEligible(direction: TranslationDirection, announceResult: Boolean = false) {
      if (!mayRender(direction) || dismissKey in dismissedMessages) {
        renderState(InlineTranslationUiState.Hidden)
        return
      }
      val stillInDb = withContext(ioDispatcher) { isCurrentInDb(message) }
      if (stillInDb && mayRender(direction) && dismissKey !in dismissedMessages) {
        renderState(InlineTranslationUiState.Unavailable, announceResult = announceResult)
      } else {
        renderState(InlineTranslationUiState.Hidden)
      }
    }

    private fun renderState(state: InlineTranslationUiState, announceResult: Boolean = false) {
      if (rows[view] !== this) return
      if (state == InlineTranslationUiState.Hidden) {
        output.render(InlineTranslationUiState.Hidden)
      } else {
        output.render(
          state = state,
          onHideOrCancel = ::dismiss,
          onRetry = ::retry,
          onDismiss = ::dismiss,
          announceResult = announceResult
        )
      }
    }

    private fun mayRender(direction: TranslationDirection): Boolean =
      canSend(direction) && hasWindowFocus() && foregroundHost() && isOnScreen()

    private fun canSend(direction: TranslationDirection): Boolean =
      rows[view] === this && visible && permitted && activeDirection() == direction && dismissKey !in dismissedMessages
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
