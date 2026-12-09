/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.colors

import android.content.Context
import android.graphics.Color
import android.os.Build
import androidx.annotation.ColorInt
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.ui.graphics.toArgb
import im.molly.app.base.ApplicationInstance
import org.signal.core.ui.compose.theme.CustomThemeColor
import org.signal.core.ui.compose.theme.UserPalettes
import org.thoughtcrime.securesms.util.DynamicTheme
import org.thoughtcrime.securesms.util.ThemePalettes
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import com.google.android.material.R as MaterialR

/**
 * Resolves the `Auto` outgoing chat bubble color when no chat wallpaper is set,
 * following the active Appearance palette and effective Light/Dark mode,
 * falling back to [COLLIE_REDWOOD] when system dynamic colors are unavailable.
 */
internal object AutoChatColors {

  @ColorInt
  internal const val COLLIE_REDWOOD: Int = 0xFF6F270F.toInt()

  private const val MIN_CONTRAST_RATIO = 4.5
  private const val DARK_PRIMARY_TEXT_ALPHA_RATIO = 0.9
  private const val ANDROID_SENT_TEXT_DARK_ALPHA = 0xE6

  fun resolve(): ChatColors {
    val context = ApplicationInstance.getOrNull()
      ?: return ChatColors.forColor(ChatColors.Id.Auto, COLLIE_REDWOOD)

    val selection = try {
      ThemePalettes.selectedId(context)
    } catch (_: RuntimeException) {
      ThemePalettes.COLLIE
    }

    val isDark = isEffectiveDark(context)
    return ChatColors.forColor(ChatColors.Id.Auto, resolveColor(context, selection, isDark))
  }

  @VisibleForTesting
  @ColorInt
  internal fun resolveColor(context: Context, selection: String, isDark: Boolean): Int {
    if (selection == ThemePalettes.COLLIE) {
      return COLLIE_REDWOOD
    }

    UserPalettes.byId(selection)?.let { palette ->
      return if (isDark) {
        palette.dark.primaryContainer.toArgb()
      } else {
        palette.light.primary.toArgb()
      }
    }

    CustomThemeColor.fromSelection(selection)?.let { seed ->
      val attr = if (isDark) MaterialR.attr.colorPrimaryContainer else MaterialR.attr.colorPrimary
      val resolved = try {
        CustomThemeColor.resolveThemeColor(context, seed, isDark, attr)
      } catch (_: RuntimeException) {
        null
      }
      return clampForOutgoingTextContrast(opaque(resolved ?: seed))
    }

    if (selection == ThemePalettes.SYSTEM) {
      return resolveSystemColor(context, isDark)
    }

    return COLLIE_REDWOOD
  }

  @VisibleForTesting
  internal fun isEffectiveDark(context: Context): Boolean {
    return when (AppCompatDelegate.getDefaultNightMode()) {
      AppCompatDelegate.MODE_NIGHT_YES -> true
      AppCompatDelegate.MODE_NIGHT_NO -> false
      else -> try {
        DynamicTheme.isDarkTheme(context)
      } catch (_: RuntimeException) {
        try {
          DynamicTheme.isEffectiveDark(context)
        } catch (_: RuntimeException) {
          false
        }
      }
    }
  }

  @ColorInt
  private fun resolveSystemColor(context: Context, isDark: Boolean): Int {
    if (Build.VERSION.SDK_INT < 31 || !DynamicTheme.isDynamicColorsAvailable()) {
      return COLLIE_REDWOOD
    }

    val resId = if (Build.VERSION.SDK_INT >= 34) {
      if (isDark) android.R.color.system_primary_container_dark else android.R.color.system_primary_light
    } else {
      if (isDark) android.R.color.system_accent1_700 else android.R.color.system_accent1_600
    }

    val resolved = try {
      context.getColor(resId)
    } catch (_: RuntimeException) {
      return COLLIE_REDWOOD
    }

    if (Color.alpha(resolved) == 0) {
      return COLLIE_REDWOOD
    }

    return clampForOutgoingTextContrast(opaque(resolved))
  }

  /**
   * Darkens overly bright colors by binary-searching an RGB scale factor so outgoing message text
   * keeps at least 4.5:1 WCAG contrast in both light (`#FFFFFF`) and dark (`#E6FFFFFF` / 90% white) modes.
   */
  @VisibleForTesting
  @ColorInt
  internal fun clampForOutgoingTextContrast(@ColorInt color: Int): Int {
    val r = (color shr 16) and 0xFF
    val g = (color shr 8) and 0xFF
    val b = color and 0xFF

    if (meetsOutgoingTextContrast(r, g, b)) {
      return opaque(color)
    }

    var low = 0.0
    var high = 1.0
    repeat(10) {
      val mid = (low + high) / 2.0
      val mr = (r * mid).toInt()
      val mg = (g * mid).toInt()
      val mb = (b * mid).toInt()
      if (meetsOutgoingTextContrast(mr, mg, mb)) {
        low = mid
      } else {
        high = mid
      }
    }

    val fr = (r * low).toInt()
    val fg = (g * low).toInt()
    val fb = (b * low).toInt()
    return (0xFF shl 24) or (fr shl 16) or (fg shl 8) or fb
  }

  private fun meetsOutgoingTextContrast(r: Int, g: Int, b: Int): Boolean {
    return contrastAgainstNinetyPercentWhite(r, g, b) >= MIN_CONTRAST_RATIO &&
      contrastAgainstAndroidDarkSentText(r, g, b) >= MIN_CONTRAST_RATIO
  }

  private fun contrastAgainstNinetyPercentWhite(r: Int, g: Int, b: Int): Double {
    val tr = 255.0 * DARK_PRIMARY_TEXT_ALPHA_RATIO + r * (1.0 - DARK_PRIMARY_TEXT_ALPHA_RATIO)
    val tg = 255.0 * DARK_PRIMARY_TEXT_ALPHA_RATIO + g * (1.0 - DARK_PRIMARY_TEXT_ALPHA_RATIO)
    val tb = 255.0 * DARK_PRIMARY_TEXT_ALPHA_RATIO + b * (1.0 - DARK_PRIMARY_TEXT_ALPHA_RATIO)
    val fgLum = relativeLuminance(tr, tg, tb, threshold = 0.03928)
    val bgLum = relativeLuminance(r.toDouble(), g.toDouble(), b.toDouble(), threshold = 0.03928)
    return contrastRatio(fgLum, bgLum)
  }

  private fun contrastAgainstAndroidDarkSentText(r: Int, g: Int, b: Int): Double {
    val invAlpha = 255 - ANDROID_SENT_TEXT_DARK_ALPHA
    val cr = (255 * ANDROID_SENT_TEXT_DARK_ALPHA + r * invAlpha) / 255
    val cg = (255 * ANDROID_SENT_TEXT_DARK_ALPHA + g * invAlpha) / 255
    val cb = (255 * ANDROID_SENT_TEXT_DARK_ALPHA + b * invAlpha) / 255
    val fgLum = relativeLuminance(cr.toDouble(), cg.toDouble(), cb.toDouble(), threshold = 0.04045)
    val bgLum = relativeLuminance(r.toDouble(), g.toDouble(), b.toDouble(), threshold = 0.04045)
    return contrastRatio(fgLum, bgLum)
  }

  private fun relativeLuminance(r: Double, g: Double, b: Double, threshold: Double): Double {
    return 0.2126 * linearize(r, threshold) +
      0.7152 * linearize(g, threshold) +
      0.0722 * linearize(b, threshold)
  }

  private fun linearize(channel: Double, threshold: Double): Double {
    val s = channel / 255.0
    return if (s <= threshold) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
  }

  private fun contrastRatio(l1: Double, l2: Double): Double {
    val lighter = max(l1, l2)
    val darker = min(l1, l2)
    return (lighter + 0.05) / (darker + 0.05)
  }

  @ColorInt
  private fun opaque(@ColorInt color: Int): Int = (0xFF shl 24) or (color and 0x00FFFFFF)
}
