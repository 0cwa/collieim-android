/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components

import android.content.res.Configuration
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.keyvalue.SignalStore

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 35)
class ComposerTextSizeTest {

  @Test
  fun composerUsesChatSizeWithPlatformFontScaling() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.runOnMainSync {
      val settings = SignalStore.settings
      val previousSize = settings.messageFontSize
      try {
        val context = instrumentation.targetContext
        val configuration = Configuration(context.resources.configuration).apply { fontScale = 1.8f }
        val scaledContext = ContextThemeWrapper(context.createConfigurationContext(configuration), R.style.Theme_Signal_DayNight_NoActionBar)
        val inflater = LayoutInflater.from(scaledContext)
        for (size in listOf(14, 22)) {
          settings.messageFontSize = size
          val panel = inflater.inflate(R.layout.conversation_input_panel, null)
          val editor = panel.findViewById<ComposeText>(R.id.embedded_text_editor)
          val expectedSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size.toFloat(), scaledContext.resources.displayMetrics)
          assertEquals(expectedSize, editor.textSize, 0.01f)
        }
      } finally {
        settings.messageFontSize = previousSize
      }
    }
  }
}
