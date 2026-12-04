package org.thoughtcrime.securesms.crypto.storage

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.signal.core.models.ServiceId
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.state.IdentityKeyStore
import org.thoughtcrime.securesms.database.IdentityTable
import org.thoughtcrime.securesms.database.model.IdentityStoreRecord
import org.thoughtcrime.securesms.keyvalue.AccountValues
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.whispersystems.signalservice.test.LibSignalLibraryUtil.assumeLibSignalSupportedOnOS
import java.util.UUID

class SignalBaseIdentityKeyStoreTest {
  companion object {
    private val ADDRESS = ServiceId.parseOrThrow(UUID.randomUUID().toString()).toString()
  }

  @Before
  fun ensureNativeSupported() {
    assumeLibSignalSupportedOnOS()
  }

  @Test
  fun `getIdentity returns the current database view on every read`() {
    val identityTable = mockk<IdentityTable>()
    val subject = SignalBaseIdentityKeyStore(mockk<Context>(), identityTable)
    val address = SignalProtocolAddress(ADDRESS, 1)
    val original = IdentityKeyPair.generate().publicKey
    val current = IdentityKeyPair.generate().publicKey

    every { identityTable.getIdentityStoreRecord(ADDRESS) } returnsMany listOf(
      mockRecord(ADDRESS, original),
      mockRecord(ADDRESS, current),
      null
    )

    assertEquals(original, subject.getIdentity(address))
    assertEquals(current, subject.getIdentity(address))
    assertNull(subject.getIdentity(address))
    verify(exactly = 3) { identityTable.getIdentityStoreRecord(ADDRESS) }
  }

  @Test
  fun `sending trust follows current verification status for the same key`() {
    val selfAci = ServiceId.ACI.from(UUID.randomUUID())
    val account = mockk<AccountValues> {
      every { requireAci() } returns selfAci
      every { pni } returns null
      every { e164 } returns null
    }
    val identityTable = mockk<IdentityTable>()
    val subject = SignalBaseIdentityKeyStore(mockk<Context>(), identityTable)
    val address = SignalProtocolAddress(ADDRESS, 1)
    val key = IdentityKeyPair.generate().publicKey
    val approved = mockRecord(ADDRESS, key).copy(verifiedStatus = IdentityTable.VerifiedStatus.VERIFIED)

    every { identityTable.getIdentityStoreRecord(ADDRESS) } returnsMany listOf(
      approved,
      approved.copy(verifiedStatus = IdentityTable.VerifiedStatus.UNVERIFIED),
      approved
    )
    mockkObject(SignalStore)
    try {
      every { SignalStore.account } returns account
      assertTrue(subject.isTrustedIdentity(address, key, IdentityKeyStore.Direction.SENDING))
      assertFalse(subject.isTrustedIdentity(address, key, IdentityKeyStore.Direction.SENDING))
      assertTrue(subject.isTrustedIdentity(address, key, IdentityKeyStore.Direction.SENDING))
    } finally {
      unmockkObject(SignalStore)
    }
  }

  @Test
  fun `isTrustedIdentity() treats any casing of the self aci as self`() {
    val selfAci = ServiceId.ACI.from(UUID.randomUUID())
    val selfIdentityKey = IdentityKeyPair.generate()
    val account = mockk<AccountValues> {
      every { requireAci() } returns selfAci
      every { pni } returns null
      every { e164 } returns null
      every { aciIdentityKey } returns selfIdentityKey
    }
    mockkObject(SignalStore)
    every { SignalStore.account } returns account

    try {
      val subject = SignalBaseIdentityKeyStore(mockk<Context>(), mockk<IdentityTable>())
      val address = SignalProtocolAddress(selfAci.toString().uppercase(), 2)

      assertFalse(subject.isTrustedIdentity(address, IdentityKey(ECKeyPair.generate().publicKey), IdentityKeyStore.Direction.RECEIVING))
      assertTrue(subject.isTrustedIdentity(address, selfIdentityKey.publicKey, IdentityKeyStore.Direction.RECEIVING))
    } finally {
      unmockkObject(SignalStore)
    }
  }

  private fun mockRecord(addressName: String, identityKey: IdentityKey): IdentityStoreRecord {
    return IdentityStoreRecord(
      addressName = addressName,
      identityKey = identityKey,
      verifiedStatus = IdentityTable.VerifiedStatus.DEFAULT,
      firstUse = false,
      timestamp = 1,
      nonblockingApproval = true
    )
  }
}
