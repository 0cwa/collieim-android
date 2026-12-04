package org.thoughtcrime.securesms.database.helpers.migration

import android.app.Application
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.storage.database.KeystoreDatabaseSecretSealer
import org.signal.storage.keyvalue.KeyValueDatabase
import org.thoughtcrime.securesms.account.OwnedPreferences

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class OwnerMigrationDependenciesTest {
  @Test
  fun `migration retains supplied owner and caches its helper`() {
    val context = ApplicationProvider.getApplicationContext<Application>()
    val preferences = mockk<SharedPreferences>()
    val helper = mockk<KeyValueDatabase>()
    val database = mockk<SQLiteDatabase>()
    every { helper.readableDatabase } returns database
    var factoryCalls = 0
    var selections = 0
    val owner = OwnedPreferences(preferences, KeystoreDatabaseSecretSealer, { suppliedContext ->
      assertSame(context, suppliedContext)
      factoryCalls++
      helper
    })
    val dependencies = OwnerMigrationDependencies { selections++; owner }

    assertEquals(0, selections)
    assertSame(preferences, dependencies.preferences(context))
    assertSame(database, dependencies.keyValueDatabase(context))
    assertSame(database, dependencies.keyValueDatabase(context))
    assertEquals(1, selections)
    assertEquals(1, factoryCalls)
  }
}
