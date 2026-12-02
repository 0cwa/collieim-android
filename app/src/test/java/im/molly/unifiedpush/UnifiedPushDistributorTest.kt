package im.molly.unifiedpush

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.testutil.MockAppDependenciesRule
import org.unifiedpush.android.connector.UnifiedPush

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class UnifiedPushDistributorTest {
  @get:Rule val dependencies = MockAppDependenciesRule()
  private val context: Context get() = ApplicationProvider.getApplicationContext()
  private val connectorPreferences get() = context.getSharedPreferences("unifiedpush.connector", Context.MODE_PRIVATE)

  @Before fun setup() {
    mockkStatic(UnifiedPush::class)
  }

  @After fun cleanup() {
    unmockkStatic(UnifiedPush::class)
  }

  @Test fun `removed saved distributor is inactive without invoking side effecting ack getter`() {
    connectorPreferences.edit().putString("unifiedpush.distributor", "org.example.removed")
      .putBoolean("unifiedpush.distributor_ack", true).commit()
    every { UnifiedPush.getDistributors(AppDependencies.application) } returns emptyList()

    assertFalse(UnifiedPushDistributor.checkIfActiveWithoutChangingDistributor())
    verify(exactly = 0) { UnifiedPush.getAckDistributor(any()) }
  }

  @Test fun `installed acknowledged distributor is active from connector snapshot`() {
    connectorPreferences.edit().putString("unifiedpush.distributor", "org.example.installed")
      .putBoolean("unifiedpush.distributor_ack", true).commit()
    every { UnifiedPush.getDistributors(AppDependencies.application) } returns listOf("org.example.installed")

    assertTrue(UnifiedPushDistributor.checkIfActiveWithoutChangingDistributor())
    verify(exactly = 0) { UnifiedPush.getAckDistributor(any()) }
  }
}
