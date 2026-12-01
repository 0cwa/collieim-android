package org.thoughtcrime.securesms.net

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import info.guardianproject.netcipher.proxy.OrbotHelper
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OrbotInstallIntentTest {
  @Test
  fun `missing store opens official Orbot download page`() {
    val context = ApplicationProvider.getApplicationContext<Context>()

    val intent = OrbotHelper.getOrbotInstallIntent(context)

    assertThat(intent.action).isEqualTo(Intent.ACTION_VIEW)
    assertThat(intent.data.toString()).isEqualTo("https://orbot.app/en/download/")
  }
}
