package org.thoughtcrime.securesms.messages.protocol

import org.signal.core.models.ServiceId
import org.signal.libsignal.protocol.NoSessionException
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.state.SessionRecord
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.SessionTable
import org.whispersystems.signalservice.api.SignalServiceAccountDataStore
import org.whispersystems.signalservice.api.SignalServiceSessionStore
import java.util.WeakHashMap
import kotlin.jvm.Throws

/**
 * An in-memory session store that is intended to be used temporarily while decrypting messages.
 */
class BufferedSessionStore private constructor(
  private val selfServiceId: ServiceId,
  private val sessions: () -> SessionTable
) : SignalServiceSessionStore {

  constructor(selfServiceId: ServiceId) : this(selfServiceId, { SignalDatabase.sessions })
  constructor(selfServiceId: ServiceId, sessions: SessionTable) : this(selfServiceId, { sessions })

  private val store: MutableMap<SignalProtocolAddress, SessionRecord> = HashMap()

  // Each object is a distinct revision, even if the same record is stored again.
  private class Mutation(val record: SessionRecord?)
  private val mutations = mutableMapOf<SignalProtocolAddress, Mutation>()
  // Weak keys let rolled-back transactions disappear without retaining their snapshots.
  private val writtenByTransaction = WeakHashMap<Any, MutableMap<SignalProtocolAddress, Mutation>>()

  override fun loadSession(address: SignalProtocolAddress): SessionRecord {
    val session: SessionRecord = store[address]
      ?: sessions().load(selfServiceId, address)
      ?: SessionRecord()

    store[address] = session

    return session
  }

  @Throws(NoSessionException::class)
  override fun loadExistingSessions(addresses: MutableList<SignalProtocolAddress>): List<SessionRecord> {
    val found: MutableList<SessionRecord?> = ArrayList(addresses.size)
    val needsDatabaseLookup: MutableList<Pair<Int, SignalProtocolAddress>> = mutableListOf()

    addresses.forEachIndexed { index, address ->
      val cached: SessionRecord? = store[address]

      if (cached != null) {
        found[index] = cached
      } else {
        needsDatabaseLookup += (index to address)
      }
    }

    if (needsDatabaseLookup.isNotEmpty()) {
      val databaseRecords: List<SessionRecord?> = sessions().load(selfServiceId, needsDatabaseLookup.map { (_, address) -> address })
      needsDatabaseLookup.forEachIndexed { databaseLookupIndex, (addressIndex, _) ->
        found[addressIndex] = databaseRecords[databaseLookupIndex]
      }
    }

    val cachedAndLoaded = found.filterNotNull()

    if (cachedAndLoaded.size != addresses.size) {
      throw NoSessionException("Failed to find one or more sessions.")
    }

    return cachedAndLoaded
  }

  override fun storeSession(address: SignalProtocolAddress, record: SessionRecord) {
    store[address] = record
    mutations[address] = Mutation(record)
  }

  override fun containsSession(address: SignalProtocolAddress): Boolean {
    return if (store.containsKey(address)) {
      true
    } else {
      val fromDatabase: SessionRecord? = sessions().load(selfServiceId, address)

      if (fromDatabase != null) {
        store[address] = fromDatabase
        return fromDatabase.hasSenderChain()
      } else {
        false
      }
    }
  }

  override fun deleteSession(address: SignalProtocolAddress) {
    store.remove(address)
    mutations[address] = Mutation(null)
  }

  override fun getSubDeviceSessions(name: String): MutableList<Int> {
    error("Should not happen during the intended usage pattern of this class")
  }

  override fun deleteAllSessions(name: String) {
    error("Should not happen during the intended usage pattern of this class")
  }

  override fun archiveSession(address: SignalProtocolAddress?) {
    error("Should not happen during the intended usage pattern of this class")
  }

  override fun getAllAddressesWithActiveSessions(addressNames: MutableList<String>): Map<SignalProtocolAddress, SessionRecord> {
    error("Should not happen during the intended usage pattern of this class")
  }

  fun flushToDisk(persistentStore: SignalServiceAccountDataStore) {
    val database = SignalDatabase.writableDatabase
    val transaction = checkNotNull(database.postSuccessfulTransactionToken) { "Session flush requires a wrapper-managed transaction" }
    val written = writtenByTransaction.getOrPut(transaction) { mutableMapOf() }

    // Register only successful writes. A later revision must survive an older commit.
    for ((address, mutation) in mutations.toMap()) {
      if (written[address] === mutation) continue
      if (mutation.record != null) {
        persistentStore.storeSession(address, mutation.record)
      } else {
        persistentStore.deleteSession(address)
      }
      written[address] = mutation
      database.runPostSuccessfulTransaction {
        if (mutations[address] === mutation) {
          mutations.remove(address)
        }
      }
    }
  }
}
