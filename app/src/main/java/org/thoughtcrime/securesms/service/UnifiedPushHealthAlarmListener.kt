package org.thoughtcrime.securesms.service

import android.content.Context
import im.molly.unifiedpush.control.ReceiverControlState
import im.molly.unifiedpush.health.PushHealth
import im.molly.unifiedpush.lifecycle.UnifiedPushAccountTransition
import im.molly.unifiedpush.lifecycle.UnifiedPushLifecycle
import org.thoughtcrime.securesms.jobs.UnifiedPushHealthJob
import org.thoughtcrime.securesms.keyvalue.SettingsValues.NotificationDeliveryMethod
import org.thoughtcrime.securesms.keyvalue.SignalStore

/** Durable hourly checks for an active CollieSocket v4 receiver route. */
class UnifiedPushHealthAlarmListener : PersistentAlarmManagerListener() {

  companion object {
    @JvmStatic
    fun schedule(context: Context?) {
      if (context == null) return
      UnifiedPushHealthAlarmListener().onReceive(context, getScheduleIntent())
    }
  }

  override fun shouldSchedule(context: Context): Boolean = synchronized(UnifiedPushLifecycle.monitor) {
    val values = SignalStore.unifiedpush
    val receiver = ReceiverControlState.parse(values.v4ReceiverState)?.takeIf { it.confirmed }
    val account = UnifiedPushAccountTransition.captureContextLocked()
    val pairing = values.pairingEndpointBinding
    val currentInstance = values.endpointInstance ?: "default"
    val routeMatches = receiver != null && account != null && receiver.accountId == account.accountId &&
      receiver.instance == account.instance && receiver.instance == currentInstance && values.endpoint != null &&
      (pairing == null || pairing.importId == receiver.importId && pairing.instance == receiver.instance &&
        pairing.accountId == account.accountId && pairing.deviceId == account.localDeviceId)

    PushHealth.isPeriodicCheckEligible(
      accountRegistered = SignalStore.account.isRegistered,
      unifiedPushSelected = SignalStore.settings.preferredNotificationMethod == NotificationDeliveryMethod.UNIFIEDPUSH,
      unifiedPushEnabled = values.enabled,
      confirmedV4Receiver = routeMatches,
      endpointAvailable = values.endpoint != null,
    )
  }

  override fun getNextScheduledExecutionTime(context: Context): Long {
    val now = System.currentTimeMillis()
    val next = PushHealth.resolveNextPeriodicCheckAt(SignalStore.unifiedpush.healthNextCheckAt, now)
    SignalStore.unifiedpush.healthNextCheckAt = next
    return next
  }

  override fun onAlarm(context: Context, scheduledTime: Long): Long {
    UnifiedPushHealthJob.enqueueScheduledV4()
    val next = PushHealth.nextPeriodicCheckAt(System.currentTimeMillis())
    SignalStore.unifiedpush.healthNextCheckAt = next
    return next
  }

  override fun onScheduleCancelled(context: Context) {
    SignalStore.unifiedpush.healthNextCheckAt = 0
  }
}
