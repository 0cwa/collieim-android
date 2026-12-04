package org.thoughtcrime.securesms.account

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class AccountStorageTest {
  @Test
  fun legacyLocationsMatchExistingStorage() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val storage = AccountStorage.legacy(context)
    assertEquals("signal.db", storage.databaseName)
    assertEquals(context.getDatabasePath("signal.db"), storage.databaseFile())
    assertEquals(context.getDir("parts", Context.MODE_PRIVATE), storage.attachmentDirectory())
  }
}
