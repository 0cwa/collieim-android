/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.util

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import io.mockk.every
import io.mockk.mockk
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [34])
class TelephonyUtilTest {

  @Test
  fun `isAnyPstnLineBusy ignores self-managed VoIP call when TelecomManager reports no managed call`() {
    val telecomManager = mockk<TelecomManager>()
    val telephonyManager = mockk<TelephonyManager>()
    val context = mockContext(
      hasReadPhoneState = true,
      telecomManager = telecomManager,
      telephonyManager = telephonyManager
    )

    every { telecomManager.isInManagedCall } returns false
    every { telecomManager.isInCall } returns true
    every { telephonyManager.callState } returns TelephonyManager.CALL_STATE_RINGING

    assertThat(TelephonyUtil.isAnyPstnLineBusy(context)).isFalse()
    assertThat(TelephonyUtil.isAnyTelecomCallInProgress(context)).isTrue()
  }

  @Test
  fun `isAnyPstnLineBusy returns true when a managed cellular call is active`() {
    val telecomManager = mockk<TelecomManager>()
    val telephonyManager = mockk<TelephonyManager>()
    val context = mockContext(
      hasReadPhoneState = true,
      telecomManager = telecomManager,
      telephonyManager = telephonyManager
    )

    every { telephonyManager.callState } returns TelephonyManager.CALL_STATE_OFFHOOK
    every { telecomManager.isInManagedCall } returns true
    every { telecomManager.isInCall } returns true

    assertThat(TelephonyUtil.isAnyPstnLineBusy(context)).isTrue()
  }

  @Test
  fun `isAnyPstnLineBusy returns false when READ_PHONE_STATE is not granted on API 31+`() {
    val telecomManager = mockk<TelecomManager>(relaxed = true)
    val telephonyManager = mockk<TelephonyManager>(relaxed = true)
    val context = mockContext(
      hasReadPhoneState = false,
      telecomManager = telecomManager,
      telephonyManager = telephonyManager
    )

    assertThat(TelephonyUtil.isAnyPstnLineBusy(context)).isFalse()
  }

  @Test
  fun `isAnyPstnLineBusy ignores aggregate call state when TelecomManager is unavailable on API 31+`() {
    val telephonyManager = mockk<TelephonyManager>()
    val context = mockContext(
      hasReadPhoneState = true,
      telecomManager = null,
      telephonyManager = telephonyManager
    )

    every { telephonyManager.callState } returns TelephonyManager.CALL_STATE_OFFHOOK

    assertThat(TelephonyUtil.isAnyPstnLineBusy(context)).isFalse()
  }

  private fun mockContext(
    hasReadPhoneState: Boolean,
    telecomManager: TelecomManager?,
    telephonyManager: TelephonyManager
  ): Context {
    val context = mockk<Context>(relaxed = true)
    every { context.checkPermission(Manifest.permission.READ_PHONE_STATE, any(), any()) } returns
      if (hasReadPhoneState) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
    every { context.getSystemService(Context.TELECOM_SERVICE) } returns telecomManager
    every { context.getSystemService(Context.TELEPHONY_SERVICE) } returns telephonyManager
    return context
  }
}
