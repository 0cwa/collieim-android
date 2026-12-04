package org.thoughtcrime.securesms.account

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.util.crypto.AttachmentSecret
import org.signal.storage.database.DatabaseSecret
import org.signal.storage.database.KeystoreDatabaseSecretSealer
import org.thoughtcrime.securesms.database.SignalDatabase
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class PrimaryDatabaseOwnerTest {
  @Test
  fun `owner publishes one helper and binds its migration preferences`() {
    val context = ApplicationProvider.getApplicationContext<Application>()
    val prefs = context.getSharedPreferences("primary-owner", Context.MODE_PRIVATE)
    val owner = OwnedPreferences(prefs, KeystoreDatabaseSecretSealer)
    val secret = mockk<DatabaseSecret>()
    val attachment = mockk<AttachmentSecret>()
    val expected = mockk<SignalDatabase>()
    val calls = AtomicInteger()
    val start = CountDownLatch(1)
    val executor = Executors.newFixedThreadPool(8)
    try {
      val results = (1..8).map {
        executor.submit<SignalDatabase> {
          check(start.await(10, TimeUnit.SECONDS))
          owner.mainDatabase(context, secret, attachment) { app, dbSecret, attachmentSecret, name, migrations ->
            calls.incrementAndGet()
            assertSame(context, app)
            assertSame(secret, dbSecret)
            assertSame(attachment, attachmentSecret)
            assertEquals(SignalDatabase.DATABASE_NAME, name)
            assertSame(prefs, migrations.preferences(app))
            expected
          }
        }
      }
      start.countDown()
      results.forEach { assertSame(expected, it.get(10, TimeUnit.SECONDS)) }
      assertEquals(1, calls.get())
    } finally {
      start.countDown()
      executor.shutdownNow()
      check(executor.awaitTermination(10, TimeUnit.SECONDS))
    }
  }

  @Test
  fun `failed construction can be retried`() {
    val context = ApplicationProvider.getApplicationContext<Application>()
    val owner = OwnedPreferences(context.getSharedPreferences("primary-retry", Context.MODE_PRIVATE), KeystoreDatabaseSecretSealer)
    val secret = mockk<DatabaseSecret>()
    val attachment = mockk<AttachmentSecret>()
    val expected = mockk<SignalDatabase>()
    assertThrows(IllegalStateException::class.java) {
      owner.mainDatabase(context, secret, attachment) { _, _, _, _, _ -> error("construction failed") }
    }
    assertSame(expected, owner.mainDatabase(context, secret, attachment) { _, _, _, _, _ -> expected })
  }
}
