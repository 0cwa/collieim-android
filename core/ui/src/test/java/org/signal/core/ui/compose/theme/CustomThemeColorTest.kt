/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.core.ui.compose.theme

import android.app.Application
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isLessThan
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CustomThemeColorTest {

  private val context: Application
    get() = ApplicationProvider.getApplicationContext()

  @Test
  fun `previewScheme derives distinct light and dark tonal schemes per seed`() {
    val tealLight = CustomThemeColor.previewScheme(context, 0xFF00897B.toInt(), dark = false)
    val tealDark = CustomThemeColor.previewScheme(context, 0xFF00897B.toInt(), dark = true)
    val crimsonLight = CustomThemeColor.previewScheme(context, 0xFFA63A5A.toInt(), dark = false)
    val crimsonDark = CustomThemeColor.previewScheme(context, 0xFFA63A5A.toInt(), dark = true)

    assertThat(tealLight.primary).isNotEqualTo(crimsonLight.primary)
    assertThat(tealDark.primary).isNotEqualTo(crimsonDark.primary)
    assertThat(tealLight.surface.luminance()).isGreaterThan(0.5f)
    assertThat(tealDark.surface.luminance()).isLessThan(0.3f)
    assertThat(crimsonLight.surface.luminance()).isGreaterThan(0.5f)
    assertThat(crimsonDark.surface.luminance()).isLessThan(0.3f)
  }

  @Test
  fun `previewScheme applies pure black only to dark base surfaces`() {
    val seed = CustomThemeColor.DEFAULT_PREVIEW_COLOR
    val darkBase = CustomThemeColor.previewScheme(context, seed, dark = true, pureBlack = false)
    val darkBlack = CustomThemeColor.previewScheme(context, seed, dark = true, pureBlack = true)
    val lightBase = CustomThemeColor.previewScheme(context, seed, dark = false, pureBlack = false)
    val lightBlack = CustomThemeColor.previewScheme(context, seed, dark = false, pureBlack = true)

    assertThat(darkBlack.surface).isEqualTo(Color.Black)
    assertThat(darkBlack.background).isEqualTo(Color.Black)
    assertThat(darkBlack.surfaceDim).isEqualTo(Color.Black)
    assertThat(darkBlack.surfaceContainerLowest).isEqualTo(Color.Black)
    assertThat(darkBlack.surfaceContainer).isEqualTo(darkBase.surfaceContainer)
    assertThat(darkBlack.primary).isEqualTo(darkBase.primary)
    assertThat(lightBlack.surface).isEqualTo(lightBase.surface)
    assertThat(lightBlack.background).isEqualTo(lightBase.background)
    assertThat(lightBlack.surfaceContainer).isEqualTo(lightBase.surfaceContainer)
    assertThat(lightBlack.primary).isEqualTo(lightBase.primary)
  }

  @Test
  fun `selection and hex helpers round trip valid seeds and reject invalid inputs`() {
    val seed = 0xFF7B4D88.toInt()
    assertThat(CustomThemeColor.hex(seed)).isEqualTo("7b4d88")
    assertThat(CustomThemeColor.selection(seed)).isEqualTo("custom:7b4d88")
    assertThat(CustomThemeColor.fromSelection("custom:7b4d88")).isEqualTo(seed)
    assertThat(CustomThemeColor.parseHex("#7B4D88")).isEqualTo(seed)
    assertThat(CustomThemeColor.parseHex(" #7B4D88 ")).isEqualTo(seed)
    assertThat(CustomThemeColor.parseHex("7b4d88")).isEqualTo(seed)
    assertThat(CustomThemeColor.parseHex("#12345")).isNull()
    assertThat(CustomThemeColor.fromSelection(CustomThemeColor.CUSTOM_ID)).isNull()
  }
}
