package org.thoughtcrime.securesms.conversation.v2

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import org.signal.core.ui.util.ThemeUtil
import org.thoughtcrime.securesms.R
import java.time.Instant
import java.time.ZoneId
import kotlin.math.max

/** A lightweight thumb for seeking long conversation histories without requesting pages while dragging. */
class ConversationHistoryScrubber @JvmOverloads constructor(
  context: Context,
  attrs: AttributeSet? = null
) : View(context, attrs) {

  private val density = resources.displayMetrics.density
  private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = ThemeUtil.getThemedColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant)
    alpha = 180
  }
  private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = ThemeUtil.getThemedColor(context, com.google.android.material.R.attr.colorSurfaceVariant)
  }
  private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = ThemeUtil.getThemedColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant)
    textSize = 14f * density
  }
  private val thumb = RectF()
  private val bubble = RectF()
  private var recyclerView: RecyclerView? = null
  internal var timestampRange: LongRange? = null
    private set
  private var fraction = 1f
  private var dragging = false
  private var gestureSnapshot: ConversationHistoryScrubSnapshot? = null
  private var selectedTimestamp: Long? = null
  private val hideRunnable = Runnable { if (!dragging) animate().alpha(0f).setDuration(250).start() }

  var onCommitTimestamp: ((Long) -> Unit)? = null
  var onCancelScrub: (() -> Unit)? = null

  init {
    isEnabled = false
    isClickable = true
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    contentDescription = context.getString(R.string.Conversation_history_scrubber)
    alpha = 0f
  }

  fun attachTo(recyclerView: RecyclerView, timestampRange: LongRange?) {
    this.recyclerView = recyclerView
    this.timestampRange = timestampRange?.takeIf { it.first <= it.last }
    if (dragging) return
    isEnabled = this.timestampRange != null
    updateFraction()
    invalidate()
  }

  fun updateFromScroll() {
    if (isEnabled && !dragging) {
      updateFraction()
      animate().alpha(1f).setDuration(100).start()
      scheduleHide()
      invalidate()
    }
  }

  private fun updateFraction() {
    val list = recyclerView ?: return
    val scrollable = max(1, list.computeVerticalScrollRange() - list.computeVerticalScrollExtent())
    fraction = (list.computeVerticalScrollOffset().toFloat() / scrollable).coerceIn(0f, 1f)
  }

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    if (!isEnabled || height <= 0) return

    val thumbHeight = 42f * density
    val centerY = thumbHeight / 2f + fraction * (height - thumbHeight)
    thumb.set(width - 6f * density, centerY - thumbHeight / 2f, width - 2f * density, centerY + thumbHeight / 2f)
    canvas.drawRoundRect(thumb, 4f * density, 4f * density, thumbPaint)

    selectedTimestamp?.let { timestamp ->
      val label = Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()).toLocalDate().toString()
      val textWidth = textPaint.measureText(label)
      val bubbleWidth = textWidth + 24f * density
      val bubbleHeight = 32f * density
      val bubbleRight = width - 18f * density
      bubble.set(bubbleRight - bubbleWidth, centerY - bubbleHeight / 2f, bubbleRight, centerY + bubbleHeight / 2f)
      canvas.drawRoundRect(bubble, 16f * density, 16f * density, bubblePaint)
      canvas.drawText(label, bubble.left + 12f * density, centerY + textPaint.textSize * .35f, textPaint)
    }
  }

  override fun onTouchEvent(event: MotionEvent): Boolean {
    if (!isEnabled) return false
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        if (event.x < width - 48f * density) return false
        val thumbHeight = 42f * density
        val thumbCenter = thumbHeight / 2f + fraction * (height - thumbHeight)
        if (alpha <= 0.05f || kotlin.math.abs(event.y - thumbCenter) > 24f * density) return false
        parent?.requestDisallowInterceptTouchEvent(true)
        dragging = true
        removeCallbacks(hideRunnable)
        animate().cancel()
        alpha = 1f
        gestureSnapshot = timestampRange?.let { ConversationHistoryScrubSnapshot(it.first, it.last) }
        updateSelection(event.y)
        return true
      }
      MotionEvent.ACTION_MOVE -> {
        if (!dragging) return false
        updateSelection(event.y)
        return true
      }
      MotionEvent.ACTION_UP -> {
        if (!dragging) return false
        updateSelection(event.y)
        val target = selectedTimestamp
        dragging = false
        isEnabled = timestampRange != null
        gestureSnapshot = null
        selectedTimestamp = null
        parent?.requestDisallowInterceptTouchEvent(false)
        invalidate()
        if (target != null) onCommitTimestamp?.invoke(target)
        scheduleHide()
        performClick()
        return true
      }
      MotionEvent.ACTION_CANCEL -> {
        if (!dragging) return false
        dragging = false
        isEnabled = timestampRange != null
        gestureSnapshot = null
        selectedTimestamp = null
        parent?.requestDisallowInterceptTouchEvent(false)
        onCancelScrub?.invoke()
        invalidate()
        return true
      }
    }
    return true
  }

  private fun updateSelection(y: Float) {
    val heightForThumb = max(1f, height - 42f * density)
    fraction = ((y - 21f * density) / heightForThumb).coerceIn(0f, 1f)
    selectedTimestamp = gestureSnapshot?.timestampAt(fraction)
    invalidate()
  }

  private fun scheduleHide() {
    removeCallbacks(hideRunnable)
    postDelayed(hideRunnable, 900)
  }

  override fun onDetachedFromWindow() {
    removeCallbacks(hideRunnable)
    animate().cancel()
    super.onDetachedFromWindow()
  }

  override fun performClick(): Boolean {
    super.performClick()
    return true
  }
}

/** Immutable timestamp bounds captured at gesture start; database positions are resolved at release. */
internal data class ConversationHistoryScrubSnapshot(val oldestTimestamp: Long, val newestTimestamp: Long) {
  fun timestampAt(fraction: Float): Long {
    val progress = fraction.coerceIn(0f, 1f).toDouble()
    return (oldestTimestamp.toDouble() + (newestTimestamp.toDouble() - oldestTimestamp.toDouble()) * progress).toLong()
      .coerceIn(oldestTimestamp, newestTimestamp)
  }
}
