/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database.helpers.migration

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.database.select
import org.signal.core.util.readToSingleObject
import org.signal.core.util.requireInt
import org.signal.core.util.requireIntOrNull
import org.thoughtcrime.securesms.testutil.SignalDatabaseMigrationRule

@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class V334_AddMessageSourceProvenanceTest {

  @get:Rule val signalDatabaseRule = SignalDatabaseMigrationRule(333)

  private val db get() = signalDatabaseRule.database

  @Test
  fun migrate_preservesExistingHistoryAsUnknown() {
    db.execSQL("PRAGMA foreign_keys = OFF")
    db.execSQL("INSERT INTO recipient (_id) VALUES (10)")
    db.execSQL("INSERT INTO thread (_id, recipient_id) VALUES (20, 10)")
    db.execSQL("INSERT INTO message (_id, date_sent, date_received, thread_id, from_recipient_id, to_recipient_id, type) VALUES (30, 100, 101, 20, 10, 10, 1)")

    V334_AddMessageSourceProvenance.migrate(ApplicationProvider.getApplicationContext(), db, 333, 334)

    val values = checkNotNull(
      db.select("source_kind", "source_device_id")
        .from("message")
        .where("_id = ?", 30)
        .run()
        .readToSingleObject { it.requireInt("source_kind") to it.requireIntOrNull("source_device_id") }
    )

    assertThat(values.first).isEqualTo(0)
    assertThat(values.second).isNull()
  }
}
