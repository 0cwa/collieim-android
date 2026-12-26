package im.molly.unifiedpush.receiver

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.util.crypto.KeyStoreHelper
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.account.AccountDatabaseContext
import org.thoughtcrime.securesms.testutil.SystemOutLogger

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class LockedPushSelectionIntentTest {
  private val context: Context get() = ApplicationProvider.getApplicationContext()
  private val tombstone = LockedPushState.Endpoint(null, null, null, "default")

  @Before fun setup() {
    Log.initialize(SystemOutLogger())
    mockkStatic(KeyStoreHelper::class)
    val sealed = mockk<KeyStoreHelper.SealedData>()
    every { sealed.serialize() } returns "fixture-sealed"
    every { KeyStoreHelper.seal(any()) } returns sealed
  }

  @After fun cleanup() = unmockkStatic(KeyStoreHelper::class)

  @Test fun `catalog contexts cannot seal or write legacy locked push state`() {
    val confirmation = LockedPushState.PairingConfirmation(
      "session", "default", "org.example.selected", "vapid", null, 123L,
      "host", "import", "key", 1L, "scope"
    )
    for (owner in listOf("a", "b")) {
      val account = AccountDatabaseContext(context, context.filesDir.resolve(owner))
      assertFalse(LockedPushState.trySavePending(account, tombstone))
      assertFalse(LockedPushState.trySaveSelection(account, tombstone, "first", confirmation.distributor))
      assertFalse(LockedPushState.savePairingConfirmation(account, confirmation))
    }

    verify(exactly = 0) { KeyStoreHelper.seal(any()) }
    assertFalse(LockedPushState.hasPending(context))
    assertNull(LockedPushState.pendingRegistration(context))
    assertFalse(LockedPushState.hasLocalPairingState(context))
  }

  @Test fun `older worker cannot clear a newer registration intent`() {
    assertTrue(LockedPushState.trySaveSelection(context, tombstone, "first", "org.example.selected"))
    assertTrue(LockedPushState.markRegistrationReady(context, "first"))
    assertTrue(LockedPushState.trySaveSelection(context, tombstone, "second", "org.example.second"))
    assertFalse(LockedPushState.clearRegistrationIfCurrent(context, "first"))
    assertEquals(LockedPushState.PendingRegistration("second", "org.example.second", false), LockedPushState.pendingRegistration(context))
    assertFalse(LockedPushState.markRegistrationReady(context, "first"))
    assertTrue(LockedPushState.markRegistrationReady(context, "second"))
    assertTrue(LockedPushState.clearRegistrationIfCurrent(context, "second"))
    assertNull(LockedPushState.pendingRegistration(context))
  }

  @Test fun `endpoint events retain the independent registration intent`() {
    assertTrue(LockedPushState.trySaveSelection(context, tombstone, "first", "org.example.selected"))
    assertTrue(LockedPushState.trySavePending(context, LockedPushState.Endpoint("https://push.example.invalid/new", "p", "a", "default")))
    assertEquals(LockedPushState.PendingRegistration("first", "org.example.selected", false), LockedPushState.pendingRegistration(context))
  }

  @Test fun `selection intent records the exact distributor needed for crash recovery`() {
    assertTrue(LockedPushState.trySaveSelection(context, tombstone, "selection-1", "org.example.intended"))
    assertEquals(
      LockedPushState.PendingRegistration("selection-1", "org.example.intended", false),
      LockedPushState.pendingRegistration(context),
    )
  }

  @Test fun `seal failure does not create an intent`() {
    every { KeyStoreHelper.seal(any()) } throws IllegalStateException("fixture")
    assertFalse(LockedPushState.trySaveSelection(context, tombstone, "first", "org.example.selected"))
    assertNull(LockedPushState.pendingRegistration(context))
  }
}
