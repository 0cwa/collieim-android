package org.thoughtcrime.securesms.account

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.storage.keyvalue.PlainTextKeyValueStore
import org.signal.storage.database.DatabaseSecretProvider
import org.thoughtcrime.securesms.BuildConfig
import org.thoughtcrime.securesms.crypto.EncryptedPreferences
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class LegacyOwnerColdInitializationTest {
  @Test
  fun `cold concurrent callers publish one configured wrapper`() {
    val owner = AccountStorage::class.java.getDeclaredField("legacyOwner").apply { isAccessible = true }
    val previous = owner.get(null)
    val binding = DatabaseSecretProvider::class.java.getDeclaredField("legacyBinding").apply { isAccessible = true }
    val previousBinding = binding.get(null)
    val application = ApplicationProvider.getApplicationContext<Application>()
    val backing = application.getSharedPreferences("cold-owner-test", Context.MODE_PRIVATE)
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val ready = CountDownLatch(8)
    val start = CountDownLatch(1)
    val calls = AtomicInteger()
    val context = object : ContextWrapper(application) {
      override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        assertEquals(BuildConfig.APPLICATION_ID, name)
        assertEquals(Context.MODE_PRIVATE, mode)
        calls.incrementAndGet()
        entered.countDown()
        check(release.await(10, TimeUnit.SECONDS))
        return backing
      }
    }
    val executor = Executors.newFixedThreadPool(8)
    try {
      owner.set(null, null)
      binding.set(null, null)
      val results = (1..8).map {
        executor.submit<SharedPreferences> {
          ready.countDown()
          check(start.await(10, TimeUnit.SECONDS))
          AccountStorage.getLegacySecurePreferences(context)
        }
      }
      assertTrue(ready.await(10, TimeUnit.SECONDS))
      start.countDown()
      assertTrue(entered.await(10, TimeUnit.SECONDS))
      release.countDown()
      val first = results.first().get(10, TimeUnit.SECONDS)
      results.forEach { assertSame(first, it.get(10, TimeUnit.SECONDS)) }
      assertEquals(1, calls.get())
      val filter = EncryptedPreferences::class.java.getDeclaredField("encryptionFilter").apply { isAccessible = true }
        .get(first) as EncryptedPreferences.EncryptPredicate
      assertFalse(filter.test(PlainTextKeyValueStore.THEME))
      assertFalse(filter.test(PlainTextKeyValueStore.DYNAMIC_COLORS_ENABLED))
      assertFalse(filter.test(PlainTextKeyValueStore.DIRECTORY_REFRESH_TIME))
      assertFalse(filter.test(PlainTextKeyValueStore.FIRST_INSTALL_VERSION))
      assertTrue(filter.test("cold-owner-sensitive-key"))
      first.edit().putString(PlainTextKeyValueStore.THEME, "dark")
        .putBoolean(PlainTextKeyValueStore.DYNAMIC_COLORS_ENABLED, true)
        .putLong(PlainTextKeyValueStore.DIRECTORY_REFRESH_TIME, 42L)
        .putInt(PlainTextKeyValueStore.FIRST_INSTALL_VERSION, 1)
      // Do not commit: EncryptedPreferences has a process-wide cache shared with other tests.
    } finally {
      release.countDown()
      executor.shutdownNow()
      check(executor.awaitTermination(10, TimeUnit.SECONDS))
      owner.set(null, previous)
      binding.set(null, previousBinding)
    }
  }
}
