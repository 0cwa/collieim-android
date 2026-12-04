package org.thoughtcrime.securesms.account

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.signal.storage.database.DatabaseSecretSealer

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class AccountRuntimeTest {
  @Test
  fun identityIsPersistedInItsPreferencesOwner() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val a = context.getSharedPreferences("runtime-a", Context.MODE_PRIVATE)
    val b = context.getSharedPreferences("runtime-b", Context.MODE_PRIVATE)
    a.edit().clear().commit()
    b.edit().clear().commit()
    val sealer = object : DatabaseSecretSealer {
      override fun seal(secret: ByteArray): String = error("unused")
      override fun unseal(sealed: String): ByteArray = error("unused")
    }
    val id = AccountRuntime(OwnedPreferences(a, sealer)).id
    assertEquals(id, AccountRuntime(OwnedPreferences(a, sealer)).id)
    assertNotEquals(id, AccountRuntime(OwnedPreferences(b, sealer)).id)
  }

  @Test
  fun deferredWorkRequiresItsOwnerAndAnAuthenticatedLocalDestination() {
    fun accepts(bound: String?, destination: String) = AccountRuntime.acceptsMessage("owner", bound, destination, "aci", "pni")
    assertTrue(accepts("owner", "aci"))
    assertTrue(accepts("owner", "pni"))
    assertTrue(accepts(null, "aci")) // Legacy job, supported only while there is one owner.
    assertFalse(accepts("old-owner", "aci"))
    assertFalse(accepts("owner", "other"))
    assertFalse(accepts(null, "other"))
    assertFalse(AccountRuntime.acceptsMessage("owner", "owner", "aci", null, null))
  }
}
