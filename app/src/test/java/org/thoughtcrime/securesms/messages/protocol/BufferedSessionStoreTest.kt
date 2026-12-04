package org.thoughtcrime.securesms.messages.protocol

import android.app.Application
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.database.withinTransaction
import org.signal.core.models.ServiceId.ACI
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.state.SessionRecord
import org.thoughtcrime.securesms.database.SQLiteDatabase
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.testutil.MockAppDependenciesRule
import org.thoughtcrime.securesms.testutil.SignalDatabaseRule
import org.whispersystems.signalservice.api.SignalServiceAccountDataStore
import java.util.UUID
import net.zetetic.database.sqlcipher.SQLiteDatabase as CipherDatabase
import net.zetetic.database.sqlcipher.SQLiteTransactionListener

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class BufferedSessionStoreTest {
  @get:Rule val appDependencies = MockAppDependenciesRule()
  @get:Rule val signalDatabaseRule = SignalDatabaseRule()
  private val buffer = BufferedSessionStore(ACI.from(UUID.randomUUID()))
  private val target: SignalServiceAccountDataStore = mockk(relaxed = true)
  private val address: SignalProtocolAddress = mockk()
  private val record: SessionRecord = mockk()

  // Exercise the real wrapper queue with a model of SQLCipher nested transactions.
  @Before fun setupTransactions() {
    var depth = 0
    val successful = mutableListOf<Boolean>()
    val childFailed = mutableListOf<Boolean>()
    lateinit var listener: SQLiteTransactionListener
    val cipher = mockk<CipherDatabase>()
    every { cipher.inTransaction() } answers { depth > 0 }
    every { cipher.beginTransactionWithListener(any<SQLiteTransactionListener>()) } answers {
      listener = firstArg()
      depth++
      successful.add(false)
      childFailed.add(false)
      listener.onBegin()
    }
    every { cipher.beginTransaction() } answers { depth++; successful.add(false); childFailed.add(false) }
    every { cipher.setTransactionSuccessful() } answers { successful[depth - 1] = true }
    every { cipher.endTransaction() } answers {
      val success = successful.removeAt(depth - 1) && !childFailed[depth - 1]
      childFailed.removeAt(depth - 1)
      depth--
      if (depth > 0 && !success) childFailed[depth - 1] = true
      if (depth == 0) { if (success) listener.onCommit() else listener.onRollback() }
    }
    val db = SQLiteDatabase(cipher)
    every { SignalDatabase.writableDatabase } returns db
  }

  private fun flush() = SignalDatabase.writableDatabase.withinTransaction { buffer.flushToDisk(target) }

  @Test fun nestedCommitAcknowledgesOnlyAfterOuterCommit() {
    buffer.storeSession(address, record)
    SignalDatabase.writableDatabase.withinTransaction {
      flush()
      flush()
    }
    flush()
    verify(exactly = 1) { target.storeSession(address, record) }
  }

  @Test fun outerRollbackRetainsMutationForRetry() {
    buffer.storeSession(address, record)
    val db = SignalDatabase.writableDatabase
    db.beginTransaction()
    try { flush() } finally { db.endTransaction() }
    flush()
    flush()
    verify(exactly = 2) { target.storeSession(address, record) }
  }

  @Test fun laterMutationSurvivesEarlierCommit() {
    val later: SessionRecord = mockk()
    buffer.storeSession(address, record)
    SignalDatabase.writableDatabase.withinTransaction {
      flush()
      buffer.storeSession(address, later)
    }
    flush()
    flush()
    verify(exactly = 1) { target.storeSession(address, record) }
    verify(exactly = 1) { target.storeSession(address, later) }
  }

  @Test fun lastStoreOrDeleteWins() {
    buffer.storeSession(address, record)
    buffer.deleteSession(address)
    flush()
    verify(exactly = 0) { target.storeSession(address, any()) }
    verify(exactly = 1) { target.deleteSession(address) }
    buffer.deleteSession(address)
    buffer.storeSession(address, record)
    flush()
    verify(exactly = 1) { target.deleteSession(address) }
    verify(exactly = 1) { target.storeSession(address, record) }
  }

  @Test fun partialFailureAcknowledgesOnlySuccessfulWrites() {
    val other: SignalProtocolAddress = mockk()
    buffer.storeSession(address, record)
    buffer.storeSession(other, record)
    var calls = 0
    every { target.storeSession(any(), any()) } answers { if (++calls == 2) throw IllegalStateException() }
    SignalDatabase.writableDatabase.withinTransaction {
      try { buffer.flushToDisk(target) } catch (_: IllegalStateException) { }
    }
    flush()
    flush()
    verify(exactly = 3) { target.storeSession(any(), record) }
  }

  @Test(expected = IllegalStateException::class) fun flushOutsideTransactionFails() {
    buffer.storeSession(address, record)
    buffer.flushToDisk(target)
  }
}
