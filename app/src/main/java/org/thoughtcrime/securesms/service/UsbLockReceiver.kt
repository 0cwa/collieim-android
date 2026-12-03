/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.service

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import androidx.annotation.MainThread
import org.signal.appsettings.collie.UsbLockMode

/** Observes Android's USB power and gadget-function snapshots while the process is alive. */
internal class UsbLockReceiver : BroadcastReceiver() {
  private var onUsbPower = false
  private var gadgetModes = 0

  override fun onReceive(context: Context, intent: Intent) {
    val risingModes = when (intent.action) {
      Intent.ACTION_BATTERY_CHANGED -> updateUsbPower(intent)
      USB_STATE -> updateGadgetModes(intent)
      else -> 0
    }

    // Consume every observed edge, even with no selected triggers or a locked key cache.
    if (!isInitialStickyBroadcast && risingModes != 0) {
      KeyCachingService.onUsbModesConnected(context, risingModes)
    }
  }

  private fun updateUsbPower(intent: Intent): Int {
    val powerSource = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
    if (powerSource == -1) return 0

    val previous = onUsbPower
    onUsbPower = powerSource == BatteryManager.BATTERY_PLUGGED_USB
    return if (onUsbPower && !previous) UsbLockMode.POWER.mask else 0
  }

  private fun updateGadgetModes(intent: Intent): Int {
    val previous = gadgetModes
    gadgetModes = 0
    if (intent.getBooleanExtra("connected", false)) {
      if (intent.getBooleanExtra("mtp", false)) gadgetModes = gadgetModes or UsbLockMode.MTP.mask
      if (intent.getBooleanExtra("ptp", false)) gadgetModes = gadgetModes or UsbLockMode.PTP.mask
      if (intent.getBooleanExtra("adb", false)) gadgetModes = gadgetModes or UsbLockMode.ADB.mask
      if (intent.getBooleanExtra("rndis", false) || intent.getBooleanExtra("ncm", false)) gadgetModes = gadgetModes or UsbLockMode.TETHERING.mask
      if (intent.getBooleanExtra("accessory", false)) gadgetModes = gadgetModes or UsbLockMode.ACCESSORY.mask
    }
    return gadgetModes and previous.inv()
  }

  companion object {
    // AOSP defines this protected sticky action outside the public SDK. OEM support may vary.
    const val USB_STATE = "android.hardware.usb.action.USB_STATE"

    @JvmStatic
    @MainThread
    fun register(application: Application) {
      val receiver = UsbLockReceiver()
      val filter = IntentFilter().apply {
        addAction(Intent.ACTION_BATTERY_CHANGED)
        addAction(USB_STATE)
      }
      // The receiver gets both initial stickies as callbacks. The registration result holds only one.
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        application.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
      } else {
        application.registerReceiver(receiver, filter)
      }
    }
  }
}
