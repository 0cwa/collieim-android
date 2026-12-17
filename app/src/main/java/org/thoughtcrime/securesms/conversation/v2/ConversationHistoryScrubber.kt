package org.thoughtcrime.securesms.conversation.v2

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.annotation.VisibleForTesting
import androidx.recyclerview.widget.RecyclerView
import org.signal.core.ui.util.ThemeUtil
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.util.DateUtils
import java.util.Locale
import kotlin.math.max

/** A lightweight thumb for seeking long conversation histories without requesting pages while dragging. */
class ConversationHistoryScrubber @JvmOverloads constructor(
  context: Context,
  attrs: AttributeSet? = null
) : View(context, attrs) {

  private val density = resources.displayMetrics.density
  private val thumbHeight = 42f * density
  private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = ThemeUtil.getThemedColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant)
    alpha = 180
  }
  private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = ThemeUtil.getThemedColor(context, com.google.android.material.R.attr.colorSurfaceVariant)
  }
  private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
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

  var bottomInsetPx: Int = 0
    set(value) {
      val clamped = max(0, value)
      if (field != clamped) {
        field = clamped
        if (dragging) {
          cancelActiveScrub()
        } else {
          invalidate()
        }
      }
    }

  var formatDate: (Long) -> String = { timestamp ->
    DateUtils.getConversationDateHeaderString(context, Locale.getDefault(), timestamp)
  }
  var onCommitTimestamp: ((Long) -> Unit)? = null
  var onCancelScrub: (() -> Unit)? = null

  @VisibleForTesting
  internal val thumbBounds: RectF
    get() = RectF(thumb)

  @VisibleForTesting
  internal val bubbleBounds: RectF
    get() = RectF(bubble)

  @VisibleForTesting
  internal var lastDrawnLabel: String? = null
    private set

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

  internal fun trackBottom(): Float = max(thumbHeight, height - bottomInsetPx.toFloat())

  private fun heightForThumb(trackBottom: Float = trackBottom()): Float = max(1f, trackBottom - thumbHeight)

  internal fun thumbCenterY(): Float {
    val trackBottom = trackBottom()
    return thumbHeight / 2f + fraction * max(0f, trackBottom - thumbHeight)
  }

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    val usableBottom = height - bottomInsetPx.toFloat()
    if (!isEnabled || height <= 0 || usableBottom < thumbHeight) {
      lastDrawnLabel = null
      return
    }

    val centerY = thumbCenterY()
    thumb.set(width - 6f * density, centerY - thumbHeight / 2f, width - 2f * density, centerY + thumbHeight / 2f)
    canvas.drawRoundRect(thumb, 4f * density, 4f * density, thumbPaint)

    selectedTimestamp?.let { timestamp ->
      val label = formatDate(timestamp)
      val horizontalPadding = 12f * density
      val bubbleHeight = 32f * density
      val minLeft = 8f * density
      val bubbleRight = max(minLeft, width - 18f * density)
      val textWidth = textPaint.measureText(label)
      val bubbleWidth = textWidth + horizontalPadding * 2f
      val unclampedLeft = bubbleRight - bubbleWidth
      val bubbleLeft = max(minLeft, unclampedLeft)
      val drawnLabel = if (unclampedLeft < minLeft) {
        val availableTextWidth = max(0f, bubbleRight - bubbleLeft - horizontalPadding * 2f)
        TextUtils.ellipsize(label, textPaint, availableTextWidth, TextUtils.TruncateAt.END).toString()
      } else {
        label
      }
      bubble.set(bubbleLeft, centerY - bubbleHeight / 2f, bubbleRight, centerY + bubbleHeight / 2f)
      lastDrawnLabel = drawnLabel
      canvas.drawRoundRect(bubble, 16f * density, 16f * density, bubblePaint)
      canvas.drawText(drawnLabel, bubble.left + horizontalPadding, centerY + textPaint.textSize * .35f, textPaint)
    } ?: run {
      lastDrawnLabel = null
    }
  }

  override fun onTouchEvent(event: MotionEvent): Boolean {
    if (!isEnabled) return false
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        val reservedTop = height - bottomInsetPx.toFloat()
        if (reservedTop <= thumbHeight || event.x < width - 48f * density || event.y > reservedTop) return false
        val thumbCenter = thumbCenterY()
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
        cancelActiveScrub()
        return true
      }
    }
    return true
  }

  private fun cancelActiveScrub() {
    dragging = false
    isEnabled = timestampRange != null
    gestureSnapshot = null
    selectedTimestamp = null
    parent?.requestDisallowInterceptTouchEvent(false)
    onCancelScrub?.invoke()
    scheduleHide()
    invalidate()
  }

  private fun updateSelection(y: Float) {
    val heightForThumb = heightForThumb()
    fraction = ((y - thumbHeight / 2f) / heightForThumb).coerceIn(0f, 1f)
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
