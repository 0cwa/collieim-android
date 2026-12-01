/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.database.MessageType
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.SignalActivityRule
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ConversationHistoryScrubberInstrumentedTest {
  @get:Rule val harness = SignalActivityRule(othersCount = 1, networkEnabled = false)

  private val instrumentation = InstrumentationRegistry.getInstrumentation()

  @Test
  fun draggingTowardOlderDatesLoadsAnOlderPage() {
    val recipientId = harness.others.single()
    SignalDatabase.recipients.setProfileSharing(recipientId, true)
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(recipientId))
    val firstDay = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(MESSAGE_COUNT.toLong())
    repeat(MESSAGE_COUNT) { index ->
      val date = firstDay + TimeUnit.DAYS.toMillis(index.toLong())
      val body = if (index % 2 == 0) "History message $index" else "History message $index\nA second line"
      val message = IncomingMessage(
        type = MessageType.NORMAL,
        from = recipientId,
        sentTimeMillis = date,
        serverTimeMillis = date,
        receivedTimeMillis = date,
        body = body
      )
      SignalDatabase.messages.insertMessageInbox(message, threadId).get()
    }
    SignalDatabase.threads.setRead(threadId)

    val capture = InstrumentationRegistry.getArguments().getString("scrubberCapture") == "true"
    val preferences = SignalStore.settings
    val previousScreenSecurity = preferences.isScreenSecurityEnabled
    var activity: MainActivity? = null

    try {
      if (capture) preferences.isScreenSecurityEnabled = false
      val intent = ConversationIntents.createBuilderSync(harness.context, recipientId, threadId)
        .build().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      harness.context.startActivity(intent)

      val views = await("scrubber and newest messages") {
        val current = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
          .filterIsInstance<MainActivity>().singleOrNull() ?: return@await null
        activity = current
        val list = current.findViewById<RecyclerView>(R.id.conversation_item_recycler) ?: return@await null
        val layout = list.layoutManager as? LinearLayoutManager ?: return@await null
        val scrubber = current.findViewById<ViewGroup>(R.id.conversation_item_recycler_frame)
          ?.children?.filterIsInstance<ConversationHistoryScrubber>()?.singleOrNull() ?: return@await null
        if (!scrubber.isEnabled || scrubber.height == 0 || layout.findViewByPosition(0) == null) return@await null
        if (capture) current.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        Views(list, layout, scrubber)
      }

      val downTime = SystemClock.uptimeMillis()
      instrumentation.runOnMainSync {
        val (list, _, scrubber) = views
        val density = scrubber.resources.displayMetrics.density
        val fraction = list.computeVerticalScrollOffset().toFloat() /
          maxOf(1, list.computeVerticalScrollRange() - list.computeVerticalScrollExtent())
        val thumbY = 21f * density + fraction.coerceIn(0f, 1f) * (scrubber.height - 42f * density)
        scrubber.alpha = 1f
        dispatch(scrubber, downTime, MotionEvent.ACTION_DOWN, thumbY)
        dispatch(scrubber, downTime, MotionEvent.ACTION_MOVE, 21f * density)
      }
      capturePause(capture, "dragging")

      instrumentation.runOnMainSync {
        dispatch(views.scrubber, downTime, MotionEvent.ACTION_UP, 21f * views.scrubber.resources.displayMetrics.density)
      }
      await("oldest portion of the history to load") {
        views.list.descendants.filterIsInstance<TextView>().firstOrNull { text ->
          val messageNumber = text.text.toString().substringBefore('\n').removePrefix("History message ").toIntOrNull()
          text.isShown && messageNumber != null && messageNumber in 0..24
        }
      }
      capturePause(capture, "older-page")
    } finally {
      instrumentation.runOnMainSync { activity?.finish() }
      preferences.isScreenSecurityEnabled = previousScreenSecurity
      SignalStore.blockUntilAllWritesFinished()
    }
  }

  private fun dispatch(view: ConversationHistoryScrubber, downTime: Long, action: Int, y: Float) {
    val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, view.width - 4f, y, 0)
    try {
      assertTrue("The scrubber must handle the gesture", view.dispatchTouchEvent(event))
    } finally {
      event.recycle()
    }
  }

  private fun <T : Any> await(description: String, read: () -> T?): T {
    val deadline = SystemClock.uptimeMillis() + 20_000
    while (SystemClock.uptimeMillis() < deadline) {
      var result: T? = null
      instrumentation.runOnMainSync { result = read() }
      result?.let { return it }
      SystemClock.sleep(100)
    }
    error("Timed out waiting for $description")
  }

  private fun capturePause(capture: Boolean, state: String) {
    if (capture) {
      println("SCRUBBER_CAPTURE_READY state=$state holdSeconds=25")
      TimeUnit.SECONDS.sleep(25)
    }
  }

  private data class Views(val list: RecyclerView, val layout: LinearLayoutManager, val scrubber: ConversationHistoryScrubber)

  companion object {
    private const val MESSAGE_COUNT = 120
  }
}
