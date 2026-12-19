/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.conversation.transcription

import org.thoughtcrime.securesms.service.KeyCachingService
import org.signal.core.util.concurrent.SignalExecutors

/** Tracks connections so lock can revoke them before delayed shutdown. */
object TranscriptionSessions {
  private val lock = Any()
  private val sessions = mutableSetOf<ScribeBinding>()
  private var locked = false

  internal fun register(session: ScribeBinding): Boolean = synchronized(lock) {
    if (locked || KeyCachingService.isLocked()) false else sessions.add(session)
  }

  internal fun remove(session: ScribeBinding) { synchronized(lock) { sessions.remove(session) } }

  @JvmStatic fun cancelAll() {
    val snapshot = synchronized(lock) {
      locked = true
      sessions.toList().also { sessions.clear(); it.forEach(ScribeBinding::revoke) }
    }
    val cleanup = Runnable { snapshot.forEach { runCatching { it.close() } } }
    try { SignalExecutors.BOUNDED.execute(cleanup) }
    catch (_: java.util.concurrent.RejectedExecutionException) { runCatching { Thread(cleanup, "scribe-cleanup").start() } }
  }

  internal fun publish(session: ScribeBinding, action: () -> Unit): Boolean = synchronized(lock) {
    if (locked || session !in sessions || KeyCachingService.isLocked()) false else { action(); true }
  }

  internal fun <T> consume(session: ScribeBinding, action: () -> T?): T? = synchronized(lock) {
    if (locked || session !in sessions || KeyCachingService.isLocked()) null else action()
  }

  @JvmStatic fun onUnlock() { synchronized(lock) { locked = false } }
}
