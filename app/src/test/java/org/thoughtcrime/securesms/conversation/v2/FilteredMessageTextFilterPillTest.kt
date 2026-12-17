/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

import android.app.Application
import android.content.Context
import android.graphics.Color
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.button.MaterialButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.thoughtcrime.securesms.R
import org.signal.core.ui.R as CoreUiR

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FilteredMessageTextFilterPillTest {

  private val app: Application
    get() = ApplicationProvider.getApplicationContext()

  @Test
  fun `filtered message layout renders compact centered pill with icon, reveal label, and 48dp touch target`() {
    val context = ContextThemeWrapper(app, R.style.TextSecure_LightNoActionBar)
    val parent = FrameLayout(context)
    val root = LayoutInflater.from(context).inflate(R.layout.collie_conversation_item_filtered_message, parent, false)
    val button = root.findViewById<MaterialButton>(R.id.filtered_message_reveal_button)

    assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, root.layoutParams.width)
    assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, root.layoutParams.height)

    val buttonParams = button.layoutParams as FrameLayout.LayoutParams
    assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, buttonParams.width)
    assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, buttonParams.height)
    assertEquals(Gravity.CENTER, buttonParams.gravity)

    val minTouchTargetPx = (48 * context.resources.displayMetrics.density).toInt()
    assertTrue("Expected minHeight >= ${minTouchTargetPx}px, was ${button.minHeight}px", button.minHeight >= minTouchTargetPx)

    val expectedLabel = context.getString(R.string.ConversationTextFilters__reveal)
    assertEquals(expectedLabel, button.text.toString())
    assertEquals(expectedLabel, button.contentDescription.toString())
    assertNotNull(button.icon)
    assertTrue("Expected visible pill border stroke", button.strokeWidth > 0)
    assertNotNull(button.backgroundTintList)
    assertNotNull(button.strokeColor)
  }

  @Test
  fun `filtered message pill resolves distinct tonal surface and border across light, dark, and pure black themes`() {
    val lightContext = ContextThemeWrapper(app, R.style.TextSecure_LightNoActionBar)
    val darkContext = ContextThemeWrapper(app, R.style.TextSecure_DarkNoActionBar)
    val pureBlackContext = ContextThemeWrapper(app, R.style.TextSecure_DarkNoActionBar).apply {
      theme.applyStyle(CoreUiR.style.ThemeOverlay_Collie_PureBlack, true)
    }

    val lightPill = inflatePill(lightContext)
    val darkPill = inflatePill(darkContext)
    val pureBlackPill = inflatePill(pureBlackContext)

    val lightFill = lightPill.backgroundTintList!!.defaultColor
    val darkFill = darkPill.backgroundTintList!!.defaultColor
    val pureBlackFill = pureBlackPill.backgroundTintList!!.defaultColor

    assertNotEquals(lightFill, darkFill)
    assertNotEquals("Pure black pill fill must remain distinct from #000000 surface", Color.BLACK, pureBlackFill)
    assertNotEquals("Pill text must contrast with pill fill in light theme", lightFill, lightPill.currentTextColor)
    assertNotEquals("Pill text must contrast with pill fill in dark theme", darkFill, darkPill.currentTextColor)
    assertNotEquals("Pill text must contrast with pill fill in pure black theme", pureBlackFill, pureBlackPill.currentTextColor)
  }

  private fun inflatePill(context: Context): MaterialButton {
    val parent = FrameLayout(context)
    val root = LayoutInflater.from(context).inflate(R.layout.collie_conversation_item_filtered_message, parent, false)
    return root.findViewById(R.id.filtered_message_reveal_button)
  }
}
