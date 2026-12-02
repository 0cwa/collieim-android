/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.core.ui.compose.theme

import android.content.Context
import android.view.ContextThemeWrapper
import androidx.annotation.ColorInt
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import org.signal.core.ui.util.ThemeUtil
import com.google.android.material.R as MaterialR

/** A device-local Appearance selection for an opaque, user-picked Material color seed. */
object CustomThemeColor {

  private const val PREFIX = "custom:"
  private val rgbPattern = Regex("[0-9a-fA-F]{6}")

  @JvmStatic
  fun selection(@ColorInt color: Int): String = PREFIX + hex(color)

  @JvmStatic
  @ColorInt
  fun fromSelection(selection: String?): Int? {
    if (selection == null || !selection.startsWith(PREFIX)) return null
    return parseHex(selection.removePrefix(PREFIX))
  }

  @ColorInt
  fun parseHex(value: String): Int? {
    val rgb = value.removePrefix("#")
    if (!rgbPattern.matches(rgb)) return null
    return rgb.toInt(16) or 0xFF000000.toInt()
  }

  fun hex(@ColorInt color: Int): String = (color and 0xFFFFFF).toString(16).padStart(6, '0')

  internal fun scheme(context: Context, @ColorInt seed: Int, dark: Boolean): ColorScheme? {
    val base = ContextThemeWrapper(context, if (dark) MaterialR.style.Theme_Material3_Dark else MaterialR.style.Theme_Material3_Light)
    val themed = DynamicColors.wrapContextIfAvailable(
      base,
      DynamicColorsOptions.Builder()
        .setThemeOverlay(MaterialR.style.ThemeOverlay_Material3_PersonalizedColors)
        .setContentBasedSource(seed)
        .build()
    )
    return if (themed === base) null else schemeFromTheme(themed, dark)
  }

  internal fun schemeFromTheme(context: Context, dark: Boolean): ColorScheme {
    fun resolve(attr: Int): Color = Color(ThemeUtil.getThemedColor(context, attr))

    return (if (dark) darkColorScheme() else lightColorScheme()).copy(
      primary = resolve(MaterialR.attr.colorPrimary),
      onPrimary = resolve(MaterialR.attr.colorOnPrimary),
      primaryContainer = resolve(MaterialR.attr.colorPrimaryContainer),
      onPrimaryContainer = resolve(MaterialR.attr.colorOnPrimaryContainer),
      inversePrimary = resolve(MaterialR.attr.colorPrimaryInverse),
      secondary = resolve(MaterialR.attr.colorSecondary),
      onSecondary = resolve(MaterialR.attr.colorOnSecondary),
      secondaryContainer = resolve(MaterialR.attr.colorSecondaryContainer),
      onSecondaryContainer = resolve(MaterialR.attr.colorOnSecondaryContainer),
      tertiary = resolve(MaterialR.attr.colorTertiary),
      onTertiary = resolve(MaterialR.attr.colorOnTertiary),
      tertiaryContainer = resolve(MaterialR.attr.colorTertiaryContainer),
      onTertiaryContainer = resolve(MaterialR.attr.colorOnTertiaryContainer),
      error = resolve(MaterialR.attr.colorError),
      onError = resolve(MaterialR.attr.colorOnError),
      errorContainer = resolve(MaterialR.attr.colorErrorContainer),
      onErrorContainer = resolve(MaterialR.attr.colorOnErrorContainer),
      background = resolve(android.R.attr.colorBackground),
      onBackground = resolve(MaterialR.attr.colorOnBackground),
      surface = resolve(MaterialR.attr.colorSurface),
      surfaceTint = resolve(MaterialR.attr.colorPrimary),
      onSurface = resolve(MaterialR.attr.colorOnSurface),
      surfaceVariant = resolve(MaterialR.attr.colorSurfaceVariant),
      onSurfaceVariant = resolve(MaterialR.attr.colorOnSurfaceVariant),
      inverseSurface = resolve(MaterialR.attr.colorSurfaceInverse),
      inverseOnSurface = resolve(MaterialR.attr.colorOnSurfaceInverse),
      surfaceDim = resolve(MaterialR.attr.colorSurfaceDim),
      surfaceBright = resolve(MaterialR.attr.colorSurfaceBright),
      surfaceContainerLowest = resolve(MaterialR.attr.colorSurfaceContainerLowest),
      surfaceContainerLow = resolve(MaterialR.attr.colorSurfaceContainerLow),
      surfaceContainer = resolve(MaterialR.attr.colorSurfaceContainer),
      surfaceContainerHigh = resolve(MaterialR.attr.colorSurfaceContainerHigh),
      surfaceContainerHighest = resolve(MaterialR.attr.colorSurfaceContainerHighest),
      outline = resolve(MaterialR.attr.colorOutline),
      outlineVariant = resolve(MaterialR.attr.colorOutlineVariant)
    )
  }
}
