/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.notifications.connected

import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.VisibleForTesting
import androidx.annotation.WorkerThread
import org.signal.core.util.concurrent.SignalExecutors
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.flags.CollieFlags
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Detects Android Auto projection state via the standard `androidx.car.app.connection`
 * ContentProvider without depending on Google Play Services or `androidx.car.app`.
 *
 * - Returns [ProjectionState.UNAVAILABLE] when the host provider is not installed (e.g. de-Googled
 *   or FOSS devices), leaving ordinary notifications untouched.
 * - Verifies that the resolved provider belongs to `com.google.android.projection.gearhead`.
 * - Fails closed to [ProjectionState.INDETERMINATE] if the provider is present but fails
 *   verification, throws, or returns an unknown state.
 */
object CarProjectionDetector {

  private val TAG: String = Log.tag(CarProjectionDetector::class.java)

  internal const val CAR_CONNECTION_AUTHORITY = "androidx.car.app.connection"
  internal const val CAR_CONNECTION_COLUMN = "CarConnectionState"
  internal const val GEARHEAD_PACKAGE = "com.google.android.projection.gearhead"

  private const val CONNECTION_TYPE_NOT_CONNECTED = 0
  private const val CONNECTION_TYPE_NATIVE = 1
  private const val CONNECTION_TYPE_PROJECTION = 2

  private val CAR_CONNECTION_URI: Uri by lazy {
    Uri.Builder()
      .scheme("content")
      .authority(CAR_CONNECTION_AUTHORITY)
      .build()
  }

  private val observerRegistered = AtomicBoolean(false)
  private val lastKnownState = AtomicReference(ProjectionState.UNAVAILABLE)

  @Volatile
  private var testStateOverride: ProjectionState? = null

  @JvmStatic
  fun currentCachedState(): ProjectionState {
    return testStateOverride ?: lastKnownState.get()
  }

  @WorkerThread
  @JvmStatic
  fun queryState(context: Context): ProjectionState {
    testStateOverride?.let { return it }

    if (!CollieFlags.androidAuto) {
      lastKnownState.set(ProjectionState.UNAVAILABLE)
      return ProjectionState.UNAVAILABLE
    }

    val providerInfo = resolveProvider(context.packageManager)
    if (providerInfo == null) {
      lastKnownState.set(ProjectionState.UNAVAILABLE)
      return ProjectionState.UNAVAILABLE
    }

    if (providerInfo.packageName != GEARHEAD_PACKAGE) {
      Log.w(TAG, "Unexpected car connection provider package; failing closed to INDETERMINATE.")
      lastKnownState.set(ProjectionState.INDETERMINATE)
      return ProjectionState.INDETERMINATE
    }

    val state = try {
      context.contentResolver.query(
        CAR_CONNECTION_URI,
        arrayOf(CAR_CONNECTION_COLUMN),
        null,
        null,
        null
      )?.use { cursor ->
        val columnIndex = cursor.getColumnIndex(CAR_CONNECTION_COLUMN)
        if (columnIndex < 0 || !cursor.moveToFirst()) {
          ProjectionState.INDETERMINATE
        } else {
          parseConnectionType(cursor.getInt(columnIndex))
        }
      } ?: ProjectionState.INDETERMINATE
    } catch (t: Throwable) {
      Log.w(TAG, "Car connection query failed; failing closed to INDETERMINATE.", t)
      ProjectionState.INDETERMINATE
    }

    lastKnownState.set(state)
    return state
  }

  @JvmStatic
  fun ensureObserving(context: Context) {
    if (!CollieFlags.androidAuto || testStateOverride != null) {
      return
    }
    if (resolveProvider(context.packageManager) == null) {
      return
    }
    if (!observerRegistered.compareAndSet(false, true)) {
      return
    }

    val appContext = context.applicationContext
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
      override fun onChange(selfChange: Boolean) {
        SignalExecutors.BOUNDED.execute {
          val previous = lastKnownState.get()
          val current = queryState(appContext)
          if (current != previous) {
            Log.i(TAG, "Car projection state changed: $previous -> $current")
            if (current.requiresConnectedRestriction) {
              NotificationActionGuard.invalidateAll()
            }
            AppDependencies.messageNotifier.updateNotification(appContext)
          }
        }
      }
    }

    try {
      appContext.contentResolver.registerContentObserver(CAR_CONNECTION_URI, false, observer)
    } catch (t: Throwable) {
      observerRegistered.set(false)
      Log.w(TAG, "Unable to register car connection observer.", t)
    }
  }

  internal fun parseConnectionType(rawType: Int): ProjectionState {
    return when (rawType) {
      CONNECTION_TYPE_NOT_CONNECTED -> ProjectionState.DISCONNECTED
      CONNECTION_TYPE_NATIVE,
      CONNECTION_TYPE_PROJECTION -> ProjectionState.CONNECTED
      else -> ProjectionState.INDETERMINATE
    }
  }

  private fun resolveProvider(pm: PackageManager) = try {
    if (Build.VERSION.SDK_INT >= 33) {
      pm.resolveContentProvider(CAR_CONNECTION_AUTHORITY, PackageManager.ComponentInfoFlags.of(0))
    } else {
      @Suppress("DEPRECATION")
      pm.resolveContentProvider(CAR_CONNECTION_AUTHORITY, 0)
    }
  } catch (t: Throwable) {
    Log.w(TAG, "Unable to resolve car connection provider.", t)
    null
  }

  @VisibleForTesting
  @JvmStatic
  fun setStateOverrideForTesting(state: ProjectionState?) {
    testStateOverride = state
    if (state != null) {
      lastKnownState.set(state)
    }
  }
}
