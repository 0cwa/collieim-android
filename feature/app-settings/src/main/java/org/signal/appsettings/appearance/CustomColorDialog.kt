/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.appsettings.appearance

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.signal.appsettings.R
import org.signal.core.ui.compose.theme.CustomThemeColor

@Composable
internal fun CustomColorDialog(initialColor: Int, onDismiss: () -> Unit, onApply: (Int) -> Unit) {
  var hex by rememberSaveable { mutableStateOf(CustomThemeColor.hex(initialColor)) }
  val color = CustomThemeColor.parseHex(hex)
  var hsv by rememberSaveable {
    mutableStateOf(FloatArray(3).also { AndroidColor.colorToHSV(initialColor, it) })
  }
  fun changeChannel(index: Int, value: Float) {
    hsv = hsv.copyOf().also { it[index] = value }
    hex = CustomThemeColor.hex(AndroidColor.HSVToColor(hsv))
  }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.preferences_appearance__choose_custom_color)) },
    text = {
      Column(Modifier.verticalScroll(rememberScrollState())) {
        if (color != null) {
          Box(
            Modifier
              .fillMaxWidth()
              .padding(bottom = 16.dp)
              .background(Color(color), RoundedCornerShape(8.dp))
              .height(32.dp)
          )
        }
        ColorChannelSlider(
          label = stringResource(R.string.preferences_appearance__hue),
          value = hsv[0],
          onValueChange = { changeChannel(0, it) }, valueRange = 0f..360f
        )
        ColorChannelSlider(
          label = stringResource(R.string.preferences_appearance__saturation),
          value = hsv[1],
          onValueChange = { changeChannel(1, it) }
        )
        ColorChannelSlider(
          label = stringResource(R.string.preferences_appearance__brightness),
          value = hsv[2],
          onValueChange = { changeChannel(2, it) }
        )
        OutlinedTextField(
          value = hex,
          onValueChange = { input ->
            hex = input
            CustomThemeColor.parseHex(input)?.let { color ->
              hsv = FloatArray(3).also { AndroidColor.colorToHSV(color, it) }
            }
          },
          label = { Text(stringResource(R.string.preferences_appearance__hex_color)) },
          supportingText = { Text(stringResource(R.string.preferences_appearance__hex_color_hint)) },
          isError = color == null,
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag(AppearanceSettingsTestTags.CUSTOM_COLOR_HEX)
        )
      }
    },
    confirmButton = {
      TextButton(
        onClick = { color?.let(onApply) },
        enabled = color != null,
        modifier = Modifier.testTag(AppearanceSettingsTestTags.CUSTOM_COLOR_APPLY)
      ) {
        Text(stringResource(android.R.string.ok))
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
    }
  )
}

@Composable
private fun ColorChannelSlider(label: String, value: Float, onValueChange: (Float) -> Unit, valueRange: ClosedFloatingPointRange<Float> = 0f..1f) {
  Text(label)
  Slider(
    value = value,
    onValueChange = onValueChange,
    valueRange = valueRange,
    modifier = Modifier.semantics { contentDescription = label }
  )
}
