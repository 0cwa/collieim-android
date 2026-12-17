/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.appsettings.appearance

import android.graphics.Color as AndroidColor
import androidx.annotation.ColorInt
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import org.signal.appsettings.R
import org.signal.core.ui.compose.SignalIcons
import org.signal.core.ui.compose.theme.CustomThemeColor
import java.util.Locale

internal val QUICK_PRESET_SEEDS: List<Int> = listOf(
  0xFF96390C.toInt(),
  0xFFC46B1A.toInt(),
  0xFF2F6B48.toInt(),
  0xFF00897B.toInt(),
  0xFF2C6DA8.toInt(),
  0xFF485D92.toInt(),
  0xFF7B4D88.toInt(),
  0xFFA63A5A.toInt()
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CustomColorDialog(
  @ColorInt initialColor: Int,
  onDismiss: () -> Unit,
  onApply: (Int) -> Unit,
  pureBlack: Boolean = false
) {
  val opaqueInitial = initialColor or 0xFF000000.toInt()
  var hex by rememberSaveable { mutableStateOf("#${CustomThemeColor.hex(opaqueInitial)}") }
  val color = CustomThemeColor.parseHex(hex)
  var lastValidColor by rememberSaveable { mutableIntStateOf(opaqueInitial) }
  var hsv by rememberSaveable {
    mutableStateOf(FloatArray(3).also { AndroidColor.colorToHSV(opaqueInitial, it) })
  }

  val context = LocalContext.current
  val isDark = isSystemInDarkTheme()
  val previewScheme = remember(context, lastValidColor, isDark, pureBlack) {
    CustomThemeColor.previewScheme(context, lastValidColor, dark = isDark, pureBlack = pureBlack)
  }
  val focusRequester = remember { FocusRequester() }
  var requestedInitialFocus by rememberSaveable { mutableStateOf(false) }

  fun selectColor(@ColorInt nextColor: Int) {
    val opaque = nextColor or 0xFF000000.toInt()
    lastValidColor = opaque
    hsv = FloatArray(3).also { AndroidColor.colorToHSV(opaque, it) }
    hex = "#${CustomThemeColor.hex(opaque)}"
  }

  fun changeChannel(index: Int, value: Float) {
    val updated = hsv.copyOf().also { it[index] = value }
    hsv = updated
    val nextColor = AndroidColor.HSVToColor(updated)
    lastValidColor = nextColor
    hex = "#${CustomThemeColor.hex(nextColor)}"
  }

  val errorText = stringResource(R.string.preferences_appearance__hex_color_error)
  val hintText = stringResource(R.string.preferences_appearance__hex_color_hint)

  AlertDialog(
    onDismissRequest = onDismiss,
    modifier = Modifier.safeDrawingPadding(),
    title = { Text(stringResource(R.string.preferences_appearance__choose_custom_color)) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TonalPreviewCard(
          seed = lastValidColor,
          scheme = previewScheme,
          isDark = isDark
        )

        Column(
          verticalArrangement = Arrangement.spacedBy(12.dp),
          modifier = Modifier
            .weight(1f, fill = false)
            .verticalScroll(rememberScrollState())
        ) {
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
              text = stringResource(R.string.preferences_appearance__preset_colors),
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(4.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp),
              maxItemsInEachRow = 4,
              modifier = Modifier.fillMaxWidth()
            ) {
              QUICK_PRESET_SEEDS.forEach { seed ->
                PresetSeedDot(
                  seed = seed,
                  selected = (lastValidColor and 0xFFFFFF) == (seed and 0xFFFFFF),
                  onClick = { selectColor(seed) }
                )
              }
            }
          }

          Column {
            ColorChannelSlider(
              label = stringResource(R.string.preferences_appearance__hue),
              value = hsv[0],
              onValueChange = { changeChannel(0, it) },
              valueRange = 0f..360f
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
          }

          Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
              text = stringResource(R.string.preferences_appearance__hex_color),
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
              value = hex,
              onValueChange = { input ->
                hex = input
                CustomThemeColor.parseHex(input)?.let { valid ->
                  lastValidColor = valid
                  hsv = FloatArray(3).also { AndroidColor.colorToHSV(valid, it) }
                }
              },
              placeholder = { Text("#6750A4") },
              isError = color == null,
              singleLine = true,
              keyboardOptions = KeyboardOptions(
                imeAction = ImeAction.Done,
                autoCorrectEnabled = false
              ),
              keyboardActions = KeyboardActions(
                onDone = { color?.let(onApply) }
              ),
              modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
                .semantics {
                  if (color == null) {
                    error(errorText)
                  }
                }
                .testTag(AppearanceSettingsTestTags.CUSTOM_COLOR_HEX)
            )
            if (color == null) {
              Text(
                text = errorText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag(AppearanceSettingsTestTags.CUSTOM_COLOR_ERROR)
              )
            } else {
              Text(
                text = hintText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }
        }
      }

      LaunchedEffect(Unit) {
        if (!requestedInitialFocus) {
          requestedInitialFocus = true
          focusRequester.requestFocus()
        }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TonalPreviewCard(
  @ColorInt seed: Int,
  scheme: ColorScheme,
  isDark: Boolean
) {
  val previewHex = "#${CustomThemeColor.hex(seed).uppercase(Locale.ROOT)}"
  val cardShape = RoundedCornerShape(16.dp)
  val bubbleShape = RoundedCornerShape(12.dp)

  Column(
    verticalArrangement = Arrangement.spacedBy(8.dp),
    modifier = Modifier
      .fillMaxWidth()
      .clip(cardShape)
      .background(scheme.surface, cardShape)
      .border(1.dp, scheme.outlineVariant, cardShape)
      .padding(12.dp)
      .testTag(AppearanceSettingsTestTags.CUSTOM_COLOR_PREVIEW)
  ) {
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
      modifier = Modifier.fillMaxWidth()
    ) {
      Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
          .background(scheme.surfaceContainer, CircleShape)
          .padding(horizontal = 10.dp, vertical = 4.dp)
      ) {
        Box(
          modifier = Modifier
            .size(10.dp)
            .background(scheme.primary, CircleShape)
        )
        Text(
          text = previewHex,
          style = MaterialTheme.typography.labelMedium,
          color = scheme.onSurface,
          modifier = Modifier.testTag(AppearanceSettingsTestTags.CUSTOM_COLOR_PREVIEW_HEX)
        )
      }

      Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
          .background(scheme.primary, CircleShape)
          .padding(horizontal = 10.dp, vertical = 4.dp)
      ) {
        Text(
          text = stringResource(R.string.preferences_appearance__custom_color_preview),
          style = MaterialTheme.typography.labelSmall,
          color = scheme.onPrimary
        )
      }
    }

    Column(
      verticalArrangement = Arrangement.spacedBy(6.dp),
      modifier = Modifier.fillMaxWidth()
    ) {
      Box(
        modifier = Modifier
          .align(Alignment.Start)
          .fillMaxWidth(0.6f)
          .height(20.dp)
          .background(scheme.surfaceContainerHighest, bubbleShape)
      )
      Box(
        modifier = Modifier
          .align(Alignment.End)
          .fillMaxWidth(0.67f)
          .height(20.dp)
          .background(if (isDark) scheme.primaryContainer else scheme.primary, bubbleShape)
      )
    }
  }
}

@Composable
private fun PresetSeedDot(
  @ColorInt seed: Int,
  selected: Boolean,
  onClick: () -> Unit
) {
  val hexLabel = "#${CustomThemeColor.hex(seed).uppercase(Locale.ROOT)}"
  val dotColor = Color(seed)
  val checkTint = if (dotColor.luminance() > 0.45f) Color.Black else Color.White

  Box(
    contentAlignment = Alignment.Center,
    modifier = Modifier
      .size(48.dp)
      .clip(CircleShape)
      .clickable(role = Role.Button, onClick = onClick)
      .semantics {
        contentDescription = hexLabel
        this.selected = selected
      }
      .testTag(AppearanceSettingsTestTags.customColorPreset(seed))
  ) {
    Box(
      contentAlignment = Alignment.Center,
      modifier = Modifier
        .size(42.dp)
        .then(if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier)
    ) {
      Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
          .size(36.dp)
          .background(dotColor, CircleShape)
          .then(if (!selected) Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape) else Modifier)
      ) {
        if (selected) {
          Icon(
            imageVector = SignalIcons.Check.imageVector,
            contentDescription = null,
            tint = checkTint,
            modifier = Modifier.size(16.dp)
          )
        }
      }
    }
  }
}

@Composable
private fun ColorChannelSlider(
  label: String,
  value: Float,
  onValueChange: (Float) -> Unit,
  valueRange: ClosedFloatingPointRange<Float> = 0f..1f
) {
  Text(label)
  Slider(
    value = value,
    onValueChange = onValueChange,
    valueRange = valueRange,
    modifier = Modifier.semantics { contentDescription = label }
  )
}
