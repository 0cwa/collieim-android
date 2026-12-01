/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation

import android.app.Application
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ConversationSwipeDirectionTest {

  @Test
  fun `swipe sign follows the layout and selected direction`() {
    assertEquals(1f, ConversationItemSwipeCallback.getSwipeSign(View.LAYOUT_DIRECTION_LTR, false), 0f)
    assertEquals(-1f, ConversationItemSwipeCallback.getSwipeSign(View.LAYOUT_DIRECTION_LTR, true), 0f)
    assertEquals(-1f, ConversationItemSwipeCallback.getSwipeSign(View.LAYOUT_DIRECTION_RTL, false), 0f)
    assertEquals(1f, ConversationItemSwipeCallback.getSwipeSign(View.LAYOUT_DIRECTION_RTL, true), 0f)
  }

  @Test
  fun `reverse swipe aligns the icon to the exposed edge in LTR and RTL`() {
    val context = ApplicationProvider.getApplicationContext<Application>()
    val bubble = View(context).apply { layout(20, 0, 140, 50) }
    val icon = View(context).apply { layout(20, 0, 60, 40) }
    val distance = ConversationSwipeAnimationHelper.TRIGGER_DX
    val progressAtThreshold = 1f

    ConversationSwipeAnimationHelper.updateReplyIconTransition(icon, bubble, distance, progressAtThreshold, 1f, false)
    val movement = icon.translationX
    assertEquals(0f, icon.rotationY, 0f)

    ConversationSwipeAnimationHelper.updateReplyIconTransition(icon, bubble, distance, progressAtThreshold, -1f, true)
    assertEquals(100f - movement, icon.x, 0f)
    assertEquals(180f, icon.rotationY, 0f)

    icon.layout(100, 0, 140, 40)
    ConversationSwipeAnimationHelper.updateReplyIconTransition(icon, bubble, distance, progressAtThreshold, 1f, true)
    assertEquals(20f + movement, icon.x, 0f)

    ConversationSwipeAnimationHelper.updateReplyIconTransition(icon, bubble, 0f, 0f, 1f, false)
    assertEquals(0f, icon.translationX, 0f)
    assertEquals(0f, icon.rotationY, 0f)
    assertEquals(0f, icon.alpha, 0f)
  }
}
