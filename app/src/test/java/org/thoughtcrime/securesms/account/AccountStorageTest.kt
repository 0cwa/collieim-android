package org.thoughtcrime.securesms.account

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.thoughtcrime.securesms.database.SignalDatabase
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class AccountStorageTest {
  @get:Rule
  val temporaryFolder = TemporaryFolder()

  @Test
  fun legacyLocationsMatchExistingStorage() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val storage = AccountStorage.legacy(context)
    assertEquals("signal.db", storage.databaseName)
    assertEquals(context.getDatabasePath("signal.db"), storage.databaseFile())
    assertEquals(context.getDir("parts", Context.MODE_PRIVATE), storage.attachmentDirectory())
  }

  @Test
  fun legacyUsesSuppliedContextEvenWhenApplicationContextIsNullOrDifferent() {
    val application = ApplicationProvider.getApplicationContext<Context>()
    for (hasApplicationContext in listOf(false, true)) {
      val root = temporaryFolder.newFolder()
      val database = File(root, SignalDatabase.DATABASE_NAME)
      val parts = File(root, "parts")
      val wrapper = object : ContextWrapper(application) {
        override fun getApplicationContext(): Context? = if (hasApplicationContext) application else null
        override fun getDatabasePath(name: String): File = File(root, name)
        override fun getDir(name: String, mode: Int): File = File(root, name)
      }

      val storage = AccountStorage.legacy(wrapper)
      assertEquals(database, storage.databaseFile())
      assertEquals(parts, storage.attachmentDirectory())
      assertEquals(database, SignalDatabase.getDatabaseFile(wrapper))
      assertFalse(SignalDatabase.databaseFileExists(wrapper))
      assertTrue(database.createNewFile())
      assertTrue(SignalDatabase.databaseFileExists(wrapper))
    }
  }
}
