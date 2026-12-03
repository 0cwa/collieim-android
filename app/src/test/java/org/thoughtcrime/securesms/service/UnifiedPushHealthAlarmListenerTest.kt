/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.service

import android.app.AlarmManager
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import im.molly.unifiedpush.control.ReceiverControlState
import im.molly.unifiedpush.control.Target
import im.molly.unifiedpush.lifecycle.UnifiedPushAccountTransition
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.keyvalue.SettingsValues.NotificationDeliveryMethod
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.keyvalue.UnifiedPushValues
import org.thoughtcrime.securesms.testutil.MockAppDependenciesRule
import org.thoughtcrime.securesms.testutil.MockSignalStoreRule
import org.thoughtcrime.securesms.testutil.SystemOutLogger
import org.signal.core.util.logging.Log

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class UnifiedPushHealthAlarmListenerTest {

  @get:Rule val dependencies = MockAppDependenciesRule()
  @get:Rule val signalStore = MockSignalStoreRule()

  private val values = mockk<UnifiedPushValues>()
  private val health = mockk<im.molly.unifiedpush.health.PushHealth.HealthStore>()
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val accountId = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
  private val endpoint = "https://push.example.invalid/endpoint"
  private val p256dh = "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4"
  private val auth = "BTBZMqHH6r4Tts7J_aSIgg"
  private val overdueAt = System.currentTimeMillis() - 1
  private var nextCheckAt = overdueAt

  @Before
  fun setUp() {
    Log.initialize(SystemOutLogger())
    mockkObject(UnifiedPushAccountTransition)
    mockkStatic(KeyCachingService::class)
    every { KeyCachingService.isLocked() } returns false
    every { SignalStore.unifiedpush } returns values
    every { SignalStore.settings.preferredNotificationMethod } returns NotificationDeliveryMethod.UNIFIEDPUSH
    every { SignalStore.account.isRegistered } returns true
    every { UnifiedPushAccountTransition.captureContextLocked() } returns UnifiedPushAccountTransition.AccountContext(
      accountId = accountId,
      localDeviceId = 3,
      pushDevice = null,
      endpoint = endpoint,
      endpointP256dh = p256dh,
      endpointAuth = auth,
      instance = "default",
    )
    val receiver = ReceiverControlState(
      receiverId = "11111111-1111-4111-8111-111111111111",
      importId = "22222222-2222-4222-8222-222222222222",
      accountId = accountId,
      bridgeDeviceId = 2,
      instance = "default",
      hostLabel = "Test bridge",
      controlKey = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8",
      epoch = 1,
      target = Target(endpoint, p256dh, auth),
      confirmed = true,
    )
    every { values.v4ReceiverState } returns receiver.serialize()
    every { values.pairingEndpointBinding } returns null
    every { values.endpointInstance } returns "default"
    every { values.endpoint } returns endpoint
    every { values.enabled } returns true
    // The automatic fallback changes the transport but keeps this selected v4 route as a recovery candidate.
    every { values.health } returns health
    every { health.fallback } returns true
    every { values.healthNextCheckAt } answers { nextCheckAt }
    every { values.healthNextCheckAt = any() } answers { nextCheckAt = firstArg() }
  }

  @After
  fun tearDown() {
    unmockkStatic(KeyCachingService::class)
    unmockkObject(UnifiedPushAccountTransition)
  }

  @Test
  fun `overdue eligible v4 alarm enqueues v4-only check and rearms during automatic fallback`() {
    UnifiedPushHealthAlarmListener.schedule(context)

    verify(exactly = 1) {
      AppDependencies.jobManager.add(match { job ->
        val serialized = job.serialize()?.decodeToString().orEmpty()
        job.getFactoryKey() == "UnifiedPushHealthJob" && serialized.contains("\"v4_only\":true")
      })
    }
    val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    val alarms = shadowOf(alarmManager).scheduledAlarms
    assertEquals("listener rearms the next hourly check", nextCheckAt, alarms.single().triggerAtTime)
    assertTrue("listener advances the overdue timestamp", nextCheckAt > overdueAt)
  }
}
