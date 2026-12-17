package org.thoughtcrime.securesms.util

import android.animation.ValueAnimator
import android.content.Context
import android.view.View
import androidx.annotation.ColorInt
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.R as MaterialR
import com.google.android.material.animation.ArgbEvaluatorCompat
import com.google.android.material.appbar.AppBarLayout
import org.signal.core.ui.util.ThemeUtil
import org.signal.core.ui.view.Stub

/**
 * Sets the view's isActivated state when the content of the attached recycler can scroll up.
 * This can be used to appropriately tint toolbar backgrounds. Also can emit the state change
 * for other purposes.
 */
open class Material3OnScrollHelper(
  private val activity: FragmentActivity,
  private val setChatFolderColor: (Int) -> Unit = {},
  private val onSetToolbarColor: (Int) -> Unit = {},
  private val onScrolledStateChanged: (Boolean) -> Unit = {},
  private val views: List<View> = emptyList(),
  private val viewStubs: List<Stub<out View>> = emptyList(),
  lifecycleOwner: LifecycleOwner
) {

  companion object {
    /**
     * Override for our single java usage.
     */
    @JvmStatic
    fun create(activity: FragmentActivity, toolbar: View): Material3OnScrollHelper {
      return Material3OnScrollHelper(activity = activity, views = listOf(toolbar), lifecycleOwner = activity)
    }
  }

  protected val isPureBlack: Boolean = ThemeUtil.isPureBlackTheme(activity)

  open val activeColorSet: ColorSet = ColorSet.from(
    activity,
    toolbarColorRes = if (isPureBlack) MaterialR.attr.colorSurface else MaterialR.attr.colorSurfaceContainer,
    chatFolderColorRes = if (isPureBlack) MaterialR.attr.colorSurfaceContainer else MaterialR.attr.colorSurface
  )
  open val inactiveColorSet: ColorSet = ColorSet.from(
    activity,
    toolbarColorRes = MaterialR.attr.colorSurface,
    chatFolderColorRes = MaterialR.attr.colorSurfaceContainer
  )

  private var animator: ValueAnimator? = null
  private var active: Boolean? = null

  init {
    lifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
      override fun onResume(owner: LifecycleOwner) {
        setColorImmediate()
      }

      override fun onDestroy(owner: LifecycleOwner) {
        animator?.cancel()
      }
    })
  }

  fun attach(nestedScrollView: NestedScrollView) {
    nestedScrollView.setOnScrollChangeListener(
      OnScrollListener().apply {
        onScrollChange(nestedScrollView, 0, 0, 0, 0)
      }
    )
  }

  fun attach(recyclerView: RecyclerView) {
    recyclerView.addOnScrollListener(
      OnScrollListener().apply {
        onScrolled(recyclerView, 0, 0)
      }
    )
  }

  fun attach(appBarLayout: AppBarLayout) {
    appBarLayout.addOnOffsetChangedListener(
      OnScrollListener().apply {
        onOffsetChanged(appBarLayout, 0)
      }
    )
  }

  /**
   * Cancels any currently running scroll animation and sets the color immediately.
   */
  fun setColorImmediate() {
    if (active == null) {
      return
    }

    animator?.cancel()
    val isActive = active == true
    val colorSet = if (isActive) activeColorSet else inactiveColorSet
    setToolbarColor(colorSet.toolbarColor)
    setChatFolderColor(colorSet.chatFolderColor)
    onScrolledStateChanged(isActive)
  }

  private fun updateActiveState(isActive: Boolean) {
    if (active == isActive) {
      return
    }

    val hadActiveState = active != null
    active = isActive

    views.forEach { it.isActivated = isActive }
    viewStubs.filter { it.resolved() }.forEach { it.get().isActivated = isActive }

    if (animator?.isRunning == true) {
      onScrolledStateChanged(isActive)
      animator?.reverse()
    } else {
      val startColorSet = if (isActive) inactiveColorSet else activeColorSet
      val endColorSet = if (isActive) activeColorSet else inactiveColorSet

      if (hadActiveState) {
        onScrolledStateChanged(isActive)
        val startToolbarColor = startColorSet.toolbarColor
        val endToolbarColor = endColorSet.toolbarColor
        val startChatFolderColor = startColorSet.chatFolderColor
        val endChatFolderColor = endColorSet.chatFolderColor

        animator = ValueAnimator.ofFloat(0f, 1f).apply {
          duration = 200
          addUpdateListener {
            setToolbarColor(ArgbEvaluatorCompat.getInstance().evaluate(it.animatedFraction, startToolbarColor, endToolbarColor))
            setChatFolderColor(ArgbEvaluatorCompat.getInstance().evaluate(it.animatedFraction, startChatFolderColor, endChatFolderColor))
          }
          start()
        }
      } else {
        setColorImmediate()
      }
    }
  }

  private fun setToolbarColor(@ColorInt color: Int) {
    views.forEach { it.setBackgroundColor(color) }
    viewStubs.filter { it.resolved() }.forEach { it.get().setBackgroundColor(color) }
    onSetToolbarColor(color)
  }

  private inner class OnScrollListener : RecyclerView.OnScrollListener(), AppBarLayout.OnOffsetChangedListener, NestedScrollView.OnScrollChangeListener {
    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
      updateActiveState(recyclerView.canScrollVertically(-1))
    }

    override fun onOffsetChanged(appBarLayout: AppBarLayout, verticalOffset: Int) {
      updateActiveState(verticalOffset != 0)
    }

    override fun onScrollChange(v: NestedScrollView, scrollX: Int, scrollY: Int, oldScrollX: Int, oldScrollY: Int) {
      updateActiveState(v.canScrollVertically(-1))
    }
  }

  /**
   * A pair of colors tied to a specific state.
   */
  data class ColorSet(
    @ColorInt val toolbarColor: Int,
    @ColorInt val chatFolderColor: Int = toolbarColor
  ) {
    companion object {
      fun from(context: Context, colorRes: Int) = ColorSet(
        ThemeUtil.getThemedColor(context, colorRes)
      )

      fun from(context: Context, toolbarColorRes: Int, chatFolderColorRes: Int) = ColorSet(
        ThemeUtil.getThemedColor(context, toolbarColorRes),
        ThemeUtil.getThemedColor(context, chatFolderColorRes)
      )
    }
  }
}
