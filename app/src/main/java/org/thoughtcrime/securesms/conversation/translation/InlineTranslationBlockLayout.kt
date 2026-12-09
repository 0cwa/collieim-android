/*
 * Copyright 2026 0cwa
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.translation

import android.content.Context
import android.util.AttributeSet
import android.widget.LinearLayout
import org.thoughtcrime.securesms.R

/**
 * Vertical [LinearLayout] for the inline translation block that measures its natural width
 * accurately under [MeasureSpec.AT_MOST] (so [org.thoughtcrime.securesms.conversation.v2.items.ShrinkWrapLinearLayout]
 * shrink-wraps short bubbles without crushing the header or error rows) and stretches its
 * divider and full-width rows when resolved or re-measured with [MeasureSpec.EXACTLY].
 */
class InlineTranslationBlockLayout @JvmOverloads constructor(
  context: Context,
  attrs: AttributeSet? = null,
  defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) {
      super.onMeasure(widthMeasureSpec, heightMeasureSpec)
      return
    }

    val maxTotalWidth = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.AT_MOST) {
      MeasureSpec.getSize(widthMeasureSpec)
    } else {
      Int.MAX_VALUE
    }
    val horizontalPadding = paddingLeft + paddingRight
    val verticalPadding = paddingTop + paddingBottom
    val childAvailableWidth = (maxTotalWidth - horizontalPadding).coerceAtLeast(0)

    var maxChildWidth = 0
    for (i in 0 until childCount) {
      val child = getChildAt(i)
      if (child.visibility == GONE || child.id == R.id.conversation_item_translation_divider) {
        continue
      }
      val lp = child.layoutParams as MarginLayoutParams
      val hMargins = lp.leftMargin + lp.rightMargin
      val vMargins = lp.topMargin + lp.bottomMargin
      val childWidthSpec = when {
        lp.width >= 0 -> MeasureSpec.makeMeasureSpec(lp.width, MeasureSpec.EXACTLY)
        maxTotalWidth == Int.MAX_VALUE -> MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        else -> MeasureSpec.makeMeasureSpec((childAvailableWidth - hMargins).coerceAtLeast(0), MeasureSpec.AT_MOST)
      }
      val childHeightSpec = getChildMeasureSpec(heightMeasureSpec, verticalPadding + vMargins, lp.height)
      child.measure(childWidthSpec, childHeightSpec)
      maxChildWidth = maxOf(maxChildWidth, child.measuredWidth + hMargins)
    }

    val desiredWidth = (maxChildWidth + horizontalPadding).coerceAtLeast(suggestedMinimumWidth)
    val resolvedWidth = resolveSize(desiredWidth, widthMeasureSpec)
    super.onMeasure(MeasureSpec.makeMeasureSpec(resolvedWidth, MeasureSpec.EXACTLY), heightMeasureSpec)
  }
}

/**
 * Horizontal [LinearLayout] for inline translation header rows that shrink-wraps weighted
 * labels to their natural width under [MeasureSpec.AT_MOST] (ellipsizing only when the
 * available bubble width is exceeded) while keeping standard weight expansion under
 * [MeasureSpec.EXACTLY] so trailing actions align with the bubble's trailing edge.
 */
class InlineTranslationHeaderLayout @JvmOverloads constructor(
  context: Context,
  attrs: AttributeSet? = null,
  defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) {
      super.onMeasure(widthMeasureSpec, heightMeasureSpec)
      return
    }

    val maxTotalWidth = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.AT_MOST) {
      MeasureSpec.getSize(widthMeasureSpec)
    } else {
      Int.MAX_VALUE
    }
    val horizontalPadding = paddingLeft + paddingRight
    val verticalPadding = paddingTop + paddingBottom
    val childAvailableWidth = (maxTotalWidth - horizontalPadding).coerceAtLeast(0)

    var usedWidth = 0
    for (i in 0 until childCount) {
      val child = getChildAt(i)
      if (child.visibility == GONE) continue
      val lp = child.layoutParams as LayoutParams
      if (lp.weight > 0f) continue

      val hMargins = lp.leftMargin + lp.rightMargin
      val vMargins = lp.topMargin + lp.bottomMargin
      val childWidthSpec = when {
        lp.width >= 0 -> MeasureSpec.makeMeasureSpec(lp.width, MeasureSpec.EXACTLY)
        maxTotalWidth == Int.MAX_VALUE -> MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        else -> MeasureSpec.makeMeasureSpec((childAvailableWidth - usedWidth - hMargins).coerceAtLeast(0), MeasureSpec.AT_MOST)
      }
      val childHeightSpec = getChildMeasureSpec(heightMeasureSpec, verticalPadding + vMargins, lp.height)
      child.measure(childWidthSpec, childHeightSpec)
      usedWidth += child.measuredWidth + hMargins
    }

    for (i in 0 until childCount) {
      val child = getChildAt(i)
      if (child.visibility == GONE) continue
      val lp = child.layoutParams as LayoutParams
      if (lp.weight <= 0f) continue

      val hMargins = lp.leftMargin + lp.rightMargin
      val vMargins = lp.topMargin + lp.bottomMargin
      val childWidthSpec = if (maxTotalWidth == Int.MAX_VALUE) {
        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
      } else {
        MeasureSpec.makeMeasureSpec((childAvailableWidth - usedWidth - hMargins).coerceAtLeast(0), MeasureSpec.AT_MOST)
      }
      val childHeightSpec = getChildMeasureSpec(heightMeasureSpec, verticalPadding + vMargins, lp.height)
      child.measure(childWidthSpec, childHeightSpec)
      usedWidth += child.measuredWidth + hMargins
    }

    val desiredWidth = (usedWidth + horizontalPadding).coerceAtLeast(suggestedMinimumWidth)
    val resolvedWidth = resolveSize(desiredWidth, widthMeasureSpec)
    super.onMeasure(MeasureSpec.makeMeasureSpec(resolvedWidth, MeasureSpec.EXACTLY), heightMeasureSpec)
  }
}
