package org.thoughtcrime.securesms.crypto.storage

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.ServiceId.PNI
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.SessionBuilder
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.message.PreKeySignalMessage
import org.signal.libsignal.protocol.message.SignalMessage
import org.signal.libsignal.protocol.state.IdentityKeyStore.Direction.SENDING
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyBundle
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.libsignal.protocol.state.impl.InMemorySignalProtocolStore
import org.thoughtcrime.securesms.database.IdentityTable.VerifiedStatus
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.messages.protocol.BufferedProtocolStore
import org.thoughtcrime.securesms.recipients.RecipientIds
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class IdentityStoreDeviceTest {

  @Before
  fun configureLocalKeys() {
    AppDependencies.networkManager.setNetworkEnabled(false)
    SignalStore.account.setAci(LOCAL_ACI)
    SignalStore.account.setPni(LOCAL_PNI)
    SignalStore.account.generateAciIdentityKeyIfNecessary()
    SignalStore.account.generatePniIdentityKeyIfNecessary()
    SignalStore.account.registrationId = 1
    SignalStore.account.pniRegistrationId = 2
  }

  @Test
  fun trustFollowsVerificationStateAcrossTransactions() {
    val peer = ACI.from(UUID.randomUUID())
    val address = SignalProtocolAddress(peer.toString(), 1)
    val key = IdentityKeyPair.generate().publicKey
    val recipient = RecipientIds.from(peer)
    val store = AppDependencies.protocolStore.aci().identities()
    store.saveIdentity(address, key)
    assertTrue(store.isTrustedIdentity(address, key, SENDING))

    val rollback = Rollback()
    try {
      SignalDatabase.runInTransaction {
        SignalDatabase.identities.setVerified(address.name, recipient, key, VerifiedStatus.UNVERIFIED)
        assertFalse(store.isTrustedIdentity(address, key, SENDING))
        throw rollback
      }
    } catch (e: Rollback) {
      assertTrue(e === rollback)
    }

    val reader = Executors.newSingleThreadExecutor()
    try {
      assertTrue(reader.submit<Boolean> { store.isTrustedIdentity(address, key, SENDING) }.get(5, TimeUnit.SECONDS))
      SignalDatabase.runInTransaction {
        SignalDatabase.identities.setVerified(address.name, recipient, key, VerifiedStatus.UNVERIFIED)
      }
      assertFalse(reader.submit<Boolean> { store.isTrustedIdentity(address, key, SENDING) }.get(5, TimeUnit.SECONDS))
    } finally {
      reader.shutdownNow()
    }

    assertEquals(VerifiedStatus.UNVERIFIED, SignalDatabase.identities.getIdentityStoreRecord(address.name)?.verifiedStatus)
    assertEquals(key, store.getIdentity(address))
  }

  @Test
  fun committedBufferedIdentityIsVisibleThroughBothStores() {
    val address = newPeerAddress()
    val key = IdentityKeyPair.generate().publicKey
    val aci = AppDependencies.protocolStore.aci().identities()
    val pni = requireNotNull(AppDependencies.protocolStore.pniOrNull()).identities()
    val buffered = BufferedProtocolStore.create()

    buffered.getAciStore().saveIdentity(address, key)
    assertEquals(key, buffered.getAciStore().getIdentity(address))
    assertNull(aci.getIdentity(address))

    SignalDatabase.runInTransaction { buffered.flushToDisk() }

    assertEquals(key, SignalDatabase.identities.getIdentityStoreRecord(address.name)?.identityKey)
    assertEquals(key, aci.getIdentity(address))
    assertEquals(key, pni.getIdentity(address))
    assertTrue(aci.isTrustedIdentity(address, key, SENDING))
    assertFalse(aci.isTrustedIdentity(address, IdentityKeyPair.generate().publicKey, SENDING))

    repeat(100) { aci.getIdentity(address) }
    val perLookupNs = LongArray(10) {
      val start = SystemClock.elapsedRealtimeNanos()
      repeat(100) { check(aci.getIdentity(address) == key) }
      (SystemClock.elapsedRealtimeNanos() - start) / 100
    }.sorted()
    val median = (perLookupNs[4] + perLookupNs[5]) / 2
    Log.i("IdentityStoreDeviceTest", "Warm identity lookup: median $median ns, max ${perLookupNs.last()} ns across ten windows of 100 reads")
  }

  @Test
  fun bufferedReceiveContinuesAnEstablishedRatchet() {
    val localAddress = SignalProtocolAddress(LOCAL_ACI.toString(), SignalStore.account.deviceId)
    val peerAddress = newPeerAddress()
    val persistent = AppDependencies.protocolStore.aci()
    val peer = InMemorySignalProtocolStore(IdentityKeyPair.generate(), 3)
    SessionBuilder(persistent, peerAddress, localAddress).process(peerBundle(peer))

    val outgoing = SessionCipher(persistent, localAddress, peerAddress)
    val peerCipher = SessionCipher(peer, peerAddress, localAddress)
    val hello = byteArrayOf(1)
    assertArrayEquals(hello, peerCipher.decrypt(PreKeySignalMessage(outgoing.encrypt(hello).serialize())))

    for (reply in listOf(byteArrayOf(2), byteArrayOf(3))) {
      val message = SignalMessage(peerCipher.encrypt(reply).serialize())
      val buffered = BufferedProtocolStore.create()
      val receiver = SessionCipher(buffered.getAciStore(), localAddress, peerAddress)
      SignalDatabase.runInTransaction {
        assertArrayEquals(reply, receiver.decrypt(message))
        buffered.flushToDisk()
      }
    }

    assertEquals(peer.identityKeyPair.publicKey, persistent.getIdentity(peerAddress))
    assertTrue(persistent.containsSession(peerAddress))
  }

  private fun peerBundle(peer: InMemorySignalProtocolStore): PreKeyBundle {
    val identity = peer.identityKeyPair
    val signed = ECKeyPair.generate()
    val signedSignature = identity.privateKey.calculateSignature(signed.publicKey.serialize())
    val kyber = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
    val kyberSignature = identity.privateKey.calculateSignature(kyber.publicKey.serialize())
    peer.storeSignedPreKey(1, SignedPreKeyRecord(1, 1, signed, signedSignature))
    peer.storeKyberPreKey(2, KyberPreKeyRecord(2, 1, kyber, kyberSignature))
    return PreKeyBundle(peer.localRegistrationId, 1, PreKeyBundle.NULL_PRE_KEY_ID, null, 1, signed.publicKey, signedSignature, identity.publicKey, 2, kyber.publicKey, kyberSignature)
  }

  private fun newPeerAddress(): SignalProtocolAddress = SignalProtocolAddress(UUID.randomUUID().toString(), 1)

  private class Rollback : RuntimeException()

  companion object {
    private val LOCAL_ACI = ACI.from(UUID.randomUUID())
    private val LOCAL_PNI = PNI.from(UUID.randomUUID())
  }
}
