package im.molly.unifiedpush

import android.content.Context
import im.molly.unifiedpush.enrollment.PairingRegistrationGate
import im.molly.unifiedpush.lifecycle.UnifiedPushLifecycle
import im.molly.unifiedpush.receiver.LockedPushState
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.unifiedpush.android.connector.UnifiedPush
import org.thoughtcrime.securesms.service.KeyCachingService

object UnifiedPushDistributor {
  private const val CONNECTOR_PREFERENCES = "unifiedpush.connector"
  private const val CONNECTOR_DISTRIBUTOR = "unifiedpush.distributor"
  private const val CONNECTOR_ACK = "unifiedpush.distributor_ack"

  @JvmStatic
  fun registerApp(vapid: String?) {
    synchronized(UnifiedPushLifecycle.monitor) {
      if (pairingRouteProtectedLocked()) return
      UnifiedPush.registerApp(AppDependencies.application, vapid = vapid)
    }
  }

  @JvmStatic
  fun unregisterApp() {
    synchronized(UnifiedPushLifecycle.monitor) {
      if (pairingRouteProtectedLocked()) return
      UnifiedPush.unregisterApp(AppDependencies.application)
      // MessagingReceiver.onUnregistered won't be called after the unregistration request
      SignalStore.unifiedpush.endpoint = null
    }
  }

  fun selectFirstDistributor() {
    val context = AppDependencies.application
    UnifiedPush.getDistributors(context).firstOrNull()?.also {
      saveDistributor(context, it)
    }
  }

  fun saveDistributor(context: Context, distributor: String): Boolean {
    synchronized(UnifiedPushLifecycle.monitor) {
      if (KeyCachingService.isLocked()) {
        val protectedOwner = im.molly.unifiedpush.receiver.LockedPushState.protectedPairingDistributor(context)
        if (protectedOwner != null && distributor != protectedOwner) return false
      } else {
        val pendingPairing = PairingRegistrationGate.current()?.binding
        if (pendingPairing != null && distributor != pendingPairing.previousDistributorId) return false
        val pairing = SignalStore.unifiedpush.pairingEndpointBinding
        val scopedInstance = pairing?.instance ?: SignalStore.unifiedpush.endpointInstance?.takeIf { PairingRegistrationGate.isPairingInstance(it) }
        val scopedOwner = pairing?.distributorId ?: if (scopedInstance != null) UnifiedPush.getSavedDistributor(context) else null
        if (scopedInstance != null && distributor != scopedOwner) {
          // The instance overload is routed through the saved distributor; clear the old scoped
          // tuple before selecting the new owner so no late callback can inherit its binding.
          if (scopedOwner != null && UnifiedPush.getSavedDistributor(context) == scopedOwner) {
            try {
              UnifiedPush.unregisterApp(context, scopedInstance)
            } catch (_: Exception) {
              return false
            }
          } else {
            return false
          }
          SignalStore.unifiedpush.setEndpointRegistration(null, null, null, null)
          im.molly.unifiedpush.receiver.LockedPushState.setProtectedPairingRoute(context, null, null)
        }
        SignalStore.unifiedpush.registrationRetryScheduled = false
      }
      UnifiedPush.saveDistributor(context, distributor)
      return true
    }
  }

  /** Read-only view of the pinned connector's saved package; its public getter may remove a stale package. */
  internal fun savedDistributorSnapshot(context: Context): String? =
    context.getSharedPreferences(CONNECTOR_PREFERENCES, Context.MODE_PRIVATE).getString(CONNECTOR_DISTRIBUTOR, null)

  internal fun canSelectForRecovery(context: Context, distributor: String): Boolean = synchronized(UnifiedPushLifecycle.monitor) {
    val pendingPairing = PairingRegistrationGate.current()?.binding
    if (pendingPairing != null && distributor != pendingPairing.previousDistributorId) return@synchronized false
    if (KeyCachingService.isLocked()) {
      LockedPushState.protectedPairingDistributor(context)?.let { return@synchronized it == distributor }
      true
    } else {
      val pairing = SignalStore.unifiedpush.pairingEndpointBinding
      val scopedOwner = pairing?.distributorId ?: SignalStore.unifiedpush.endpointInstance
        ?.takeIf { PairingRegistrationGate.isPairingInstance(it) }?.let { savedDistributorSnapshot(context) }
      scopedOwner == null || scopedOwner == distributor
    }
  }

  fun checkIfActive(): Boolean = UnifiedPush.getAckDistributor(AppDependencies.application) != null

  internal fun checkIfActiveWithoutChangingDistributor(): Boolean {
    val context = AppDependencies.application
    val preferences = context.getSharedPreferences(CONNECTOR_PREFERENCES, Context.MODE_PRIVATE)
    val saved = preferences.getString(CONNECTOR_DISTRIBUTOR, null) ?: return false
    if (!preferences.getBoolean(CONNECTOR_ACK, false)) return false
    // getAckDistributor broadcasts local unregistration when the saved provider is missing. The
    // receiver removes the connector's saved distributor after that broadcast, so first inspect
    // the installed set without invoking the side-effecting getter during recovery.
    return saved in UnifiedPush.getDistributors(context)
  }

  /** A default instance can never replace or unregister a pairing-scoped connector route. */
  private fun pairingRouteProtectedLocked(): Boolean {
    check(Thread.holdsLock(UnifiedPushLifecycle.monitor))
    val values = SignalStore.unifiedpush
    val pairingRoute = values.pairingEndpointBinding != null ||
      PairingRegistrationGate.isPairingInstance(values.endpointInstance ?: "")
    return PairingRegistrationGate.blocksLegacyRelay(pairingRoute)
  }
}
