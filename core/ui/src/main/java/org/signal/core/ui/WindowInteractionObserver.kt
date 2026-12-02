/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.core.ui

import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import androidx.annotation.RequiresApi
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.accessibility.AccessibilityNodeProviderCompat

object WindowInteractionObserver {

  @JvmStatic
  fun observeDialog(window: Window, onInteraction: Runnable) {
    val callback = window.callback ?: return
    if (callback is InteractionCallback) return
    window.callback = InteractionCallback(callback, onInteraction)
    observeAccessibility(window, onInteraction)
  }

  @JvmStatic
  fun observeAccessibility(window: Window, onInteraction: Runnable) {
    val decor = window.decorView
    if (Build.VERSION.SDK_INT >= 29) {
      observeAccessibilityActions(decor, onInteraction, reportDescendantEvents = true)
      val accessibility = decor.context.getSystemService(AccessibilityManager::class.java)
      decor.viewTreeObserver.addOnGlobalLayoutListener {
        if (accessibility?.isTouchExplorationEnabled == true) {
          observeScrollableDescendants(decor, onInteraction)
        }
      }
    } else if (ViewCompat.getAccessibilityDelegate(decor) == null) {
      ViewCompat.setAccessibilityDelegate(decor, InteractionAccessibilityDelegate(View.AccessibilityDelegate(), onInteraction, true))
    }
  }

  @RequiresApi(29)
  private fun observeScrollableDescendants(view: View, onInteraction: Runnable) {
    if (view !is ViewGroup) return
    for (index in 0 until view.childCount) {
      val child = view.getChildAt(index)
      if (ViewCompat.getAccessibilityDelegate(child) !is InteractionAccessibilityDelegate &&
        (child.accessibilityNodeProvider != null ||
          child.canScrollVertically(-1) || child.canScrollVertically(1) ||
          child.canScrollHorizontally(-1) || child.canScrollHorizontally(1))
      ) {
        observeAccessibilityActions(child, onInteraction, reportDescendantEvents = false)
      }
      observeScrollableDescendants(child, onInteraction)
    }
  }

  @RequiresApi(29)
  private fun observeAccessibilityActions(view: View, onInteraction: Runnable, reportDescendantEvents: Boolean) {
    val existing = view.accessibilityDelegate ?: View.AccessibilityDelegate()
    ViewCompat.setAccessibilityDelegate(view, InteractionAccessibilityDelegate(existing, onInteraction, reportDescendantEvents))
  }

  private class InteractionAccessibilityDelegate(
    private val original: View.AccessibilityDelegate,
    private val onInteraction: Runnable,
    private val reportDescendantEvents: Boolean
  ) : AccessibilityDelegateCompat(original) {

    override fun onRequestSendAccessibilityEvent(host: ViewGroup, child: View, event: AccessibilityEvent): Boolean {
      val allowed = super.onRequestSendAccessibilityEvent(host, child, event)
      if (allowed && reportDescendantEvents) {
        when (event.eventType) {
          AccessibilityEvent.TYPE_VIEW_CLICKED,
          AccessibilityEvent.TYPE_VIEW_LONG_CLICKED,
          AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED,
          AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY -> onInteraction.run()
        }
      }
      return allowed
    }

    override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
      return super.performAccessibilityAction(host, action, args).also { reportScroll(action, it) }
    }

    override fun getAccessibilityNodeProvider(host: View): AccessibilityNodeProviderCompat? {
      val provider = original.getAccessibilityNodeProvider(host) ?: return null
      return AccessibilityNodeProviderCompat(object : AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? =
          provider.createAccessibilityNodeInfo(virtualViewId)

        override fun findAccessibilityNodeInfosByText(text: String, virtualViewId: Int): List<AccessibilityNodeInfo>? =
          provider.findAccessibilityNodeInfosByText(text, virtualViewId)

        override fun findFocus(focus: Int): AccessibilityNodeInfo? = provider.findFocus(focus)

        override fun addExtraDataToAccessibilityNodeInfo(virtualViewId: Int, info: AccessibilityNodeInfo, extraDataKey: String, arguments: Bundle?) {
          provider.addExtraDataToAccessibilityNodeInfo(virtualViewId, info, extraDataKey, arguments)
        }

        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean =
          provider.performAction(virtualViewId, action, arguments).also { reportScroll(action, it) }
      })
    }

    private fun reportScroll(action: Int, handled: Boolean) {
      if (handled && action in scrollActions) {
        onInteraction.run()
      }
    }
  }

  private val scrollActions = setOf(
    AccessibilityActionCompat.ACTION_SCROLL_FORWARD.id,
    AccessibilityActionCompat.ACTION_SCROLL_BACKWARD.id,
    AccessibilityActionCompat.ACTION_SCROLL_UP.id,
    AccessibilityActionCompat.ACTION_SCROLL_DOWN.id,
    AccessibilityActionCompat.ACTION_SCROLL_LEFT.id,
    AccessibilityActionCompat.ACTION_SCROLL_RIGHT.id,
    AccessibilityActionCompat.ACTION_SCROLL_TO_POSITION.id
  )

  private class InteractionCallback(
    private val callback: Window.Callback,
    private val onInteraction: Runnable
  ) : Window.Callback by callback {
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
      onInteraction.run()
      return callback.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
      onInteraction.run()
      return callback.dispatchKeyEvent(event)
    }
  }
}
