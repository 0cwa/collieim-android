package org.thoughtcrime.securesms.database

import android.app.Application
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import net.zetetic.database.sqlcipher.SQLiteDatabase as CipherDatabase
import net.zetetic.database.sqlcipher.SQLiteTransactionListener

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class DatabaseObserverOwnerTest {
  // Model SQLCipher's outer transaction listener and nested success propagation while exercising
  // the production SQLiteDatabase callback queue and DatabaseObserver executor.
  private class Connection {
    private var depth = 0
    private var successful = mutableListOf<Boolean>()
    private var childFailed = mutableListOf<Boolean>()
    var failBegin = false
    var failEnd = false
    private lateinit var listener: SQLiteTransactionListener
    private val cipher = mockk<CipherDatabase>()
    val db = SQLiteDatabase(cipher)
    val anotherWrapper = SQLiteDatabase(cipher)

    init {
      every { cipher.inTransaction() } answers { depth > 0 }
      every { cipher.beginTransactionWithListener(any<SQLiteTransactionListener>()) } answers {
        if (failBegin) throw IllegalStateException("begin")
        listener = firstArg()
        depth++
        successful.add(false)
        childFailed.add(false)
        listener.onBegin()
      }
      every { cipher.beginTransaction() } answers { depth++; successful.add(false); childFailed.add(false) }
      every { cipher.setTransactionSuccessful() } answers { successful[depth - 1] = true }
      every { cipher.endTransaction() } answers {
        val marked = successful.removeAt(depth - 1)
        val success = marked && !childFailed.removeAt(depth - 1)
        depth--
        if (depth > 0 && !success) childFailed[depth - 1] = true
        if (depth == 0) {
          if (success) listener.onCommit() else listener.onRollback()
          if (failEnd) throw IllegalStateException("end")
        }
      }
    }
  }

  @Test
  fun transactionEdgesAndQueueCleanup() {
    val a = Connection()
    val b = Connection()
    val events = mutableListOf<String>()
    a.db.runPostSuccessfulTransaction("outside") { events.add("outside") }
    a.db.beginTransaction()
    a.db.beginTransaction()
    a.anotherWrapper.runPostSuccessfulTransaction("key") { events.add("rollback") }
    a.db.setTransactionSuccessful()
    a.db.endTransaction()
    a.db.endTransaction()
    a.db.beginTransaction()
    a.db.beginTransaction()
    a.db.runPostSuccessfulTransaction("key") { events.add("child failure") }
    a.db.endTransaction()
    a.db.setTransactionSuccessful()
    a.db.endTransaction()
    a.db.beginTransaction()
    a.db.runPostSuccessfulTransaction("key") { events.add("a") }
    a.anotherWrapper.runPostSuccessfulTransaction("key") { events.add("duplicate") }
    b.failBegin = true
    try { b.db.beginTransaction() } catch (_: IllegalStateException) { }
    b.failBegin = false
    b.db.beginTransaction()
    b.db.runPostSuccessfulTransaction("key") { events.add("b") }
    b.db.setTransactionSuccessful()
    b.db.endTransaction()
    a.db.setTransactionSuccessful()
    a.db.endTransaction()
    a.failEnd = true
    a.db.beginTransaction()
    a.db.runPostSuccessfulTransaction { events.add("failed end") }
    a.db.setTransactionSuccessful()
    try { a.db.endTransaction() } catch (_: IllegalStateException) { }
    a.failEnd = false
    a.db.beginTransaction()
    a.db.runPostSuccessfulTransaction { events.add("next") }
    a.db.setTransactionSuccessful()
    a.db.endTransaction()
    a.db.beginTransaction()
    a.db.runPostSuccessfulTransaction { throw IllegalStateException("callback") }
    a.db.runPostSuccessfulTransaction { events.add("after exception") }
    a.db.setTransactionSuccessful()
    try { a.db.endTransaction() } catch (_: IllegalStateException) { }
    a.db.beginTransaction()
    a.db.runPostSuccessfulTransaction { events.add("clean") }
    a.db.setTransactionSuccessful()
    a.db.endTransaction()
    assertEquals(listOf("outside", "b", "a", "next", "clean"), events)
  }

  @Test
  fun ownerNotificationsWaitForOutermostCommitAndDoNotLeakBetweenConnections() {
    val connectionA = Connection()
    val a = connectionA.db
    val b = Connection().db
    val global = mockk<SignalDatabase>()
    every { global.signalWritableDatabase } returns b
    val field = SignalDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }
    val previous = field.get(null)
    SignalDatabase.setSignalDatabaseInstanceForTesting(global)
    val observer = DatabaseObserver()
    var events = 0
    observer.registerConversationListObserver { events++ }
    observer.flush()
    try {
      a.beginTransaction()
      observer.notifyConversationListListeners(connectionA.anotherWrapper)
      observer.flush()
      assertEquals(0, events)
      a.endTransaction()
      observer.flush()
      assertEquals(0, events)

      a.beginTransaction()
      a.beginTransaction()
      observer.notifyConversationListListeners(connectionA.anotherWrapper)
      a.setTransactionSuccessful()
      a.endTransaction()
      observer.flush()
      assertEquals(0, events)
      // A second connection committing the same dedupe key must not drain A's queue.
      b.beginTransaction()
      observer.notifyConversationListListeners()
      b.setTransactionSuccessful()
      b.endTransaction()
      observer.flush()
      assertEquals(1, events)
      a.setTransactionSuccessful()
      a.endTransaction()
      observer.flush()
      assertEquals(2, events)
    } finally {
      field.set(null, previous)
    }
  }
}
