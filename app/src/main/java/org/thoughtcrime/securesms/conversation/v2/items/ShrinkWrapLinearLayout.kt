/*
 * Copyright 2024 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2.items

import android.content.Context
import android.util.AttributeSet
import android.view.View
import androidx.appcompat.widget.LinearLayoutCompat
import org.thoughtcrime.securesms.R

/**
 * Custom LinearLayoutCompat that will intercept EXACTLY measure-specs and
 * overwrite them with AT_MOST. This guarantees that wrap_content is respected
 * when the Layout is within a constraintlayout.
 */
class ShrinkWrapLinearLayout @JvmOverloads constructor(
  context: Context,
  attrs: AttributeSet? = null
) : LinearLayoutCompat(context, attrs) {
  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    val shrinkWrapWidthSpec = shrinkWrapWidthMeasureSpec(widthMeasureSpec)
    super.onMeasure(shrinkWrapWidthSpec, heightMeasureSpec)
    stretchTranslationContainerIfNeeded(heightMeasureSpec)
  }

  private fun stretchTranslationContainerIfNeeded(heightMeasureSpec: Int) {
    val translationContainer = findViewById<View>(R.id.conversation_item_translation_container) ?: return
    if (translationContainer.visibility != VISIBLE || translationContainer.parent !== this) {
      return
    }
    val lp = translationContainer.layoutParams as? MarginLayoutParams ?: return
    val availableContentWidth = (measuredWidth - paddingLeft - paddingRight - lp.leftMargin - lp.rightMargin).coerceAtLeast(0)
    if (translationContainer.measuredWidth >= availableContentWidth) {
      return
    }

    val previousHeight = translationContainer.measuredHeight
    val usedHeight = (measuredHeight - previousHeight).coerceAtLeast(paddingTop + paddingBottom + lp.topMargin + lp.bottomMargin)
    val childHeightSpec = getChildMeasureSpec(heightMeasureSpec, usedHeight, lp.height)
    translationContainer.measure(
      MeasureSpec.makeMeasureSpec(availableContentWidth, MeasureSpec.EXACTLY),
      childHeightSpec
    )

    val heightDelta = translationContainer.measuredHeight - previousHeight
    if (heightDelta != 0) {
      val updatedHeight = resolveSizeAndState(
        (measuredHeight + heightDelta).coerceAtLeast(suggestedMinimumHeight),
        heightMeasureSpec,
        0
      )
      setMeasuredDimension(measuredWidthAndState, updatedHeight)
    }
  }

  private fun shrinkWrapWidthMeasureSpec(widthMeasureSpec: Int): Int {
    val mode = MeasureSpec.getMode(widthMeasureSpec)
    val size = MeasureSpec.getSize(widthMeasureSpec)

    return if (mode == MeasureSpec.EXACTLY) {
      MeasureSpec.makeMeasureSpec(size, MeasureSpec.AT_MOST)
    } else {
      widthMeasureSpec
    }
  }
}
