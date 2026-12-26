/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.keyvalue

import org.signal.storage.keyvalue.KeyValueStore
import org.signal.storage.keyvalue.SignalStoreValues
import org.thoughtcrime.securesms.notifications.connected.ConnectedDeviceExposureMode
import org.thoughtcrime.securesms.notifications.connected.ConnectedDevicePolicySettings
import java.util.concurrent.atomic.AtomicLong

/**
 * Device-local restrictions and per-account disclosure consent for Android Auto and connected-device
 * notification privacy. All entries are excluded from V1/V2 backups and device exports so restored
 * devices and new accounts always start in the safest mode until explicitly configured on this device.
 */
class AndroidAutoValues(store: KeyValueStore) : SignalStoreValues(store) {

  companion object {
    internal const val CONNECTED_MODE = "collie.android_auto.connected_mode"
    internal const val ALLOW_VOICE_REPLIES = "collie.android_auto.allow_voice_replies"
    internal const val ALWAYS_WITHHOLD_EXCLUDED = "collie.android_auto.always_withhold_excluded"
    internal const val SUPPRESS_WATCH_BRIDGING_FOR_EXCLUDED = "collie.android_auto.suppress_watch_bridging_for_excluded"
    internal const val EXCLUDE_DISAPPEARING = "collie.android_auto.exclude_disappearing"
    internal const val EXCLUDE_VIEW_ONCE = "collie.android_auto.exclude_view_once"
    internal const val EXCLUDE_ARCHIVED = "collie.android_auto.exclude_archived"
    internal const val EXCLUDE_MESSAGE_REQUESTS = "collie.android_auto.exclude_message_requests"
    internal const val EXCLUDE_VOICE_TRANSCRIPTS = "collie.android_auto.exclude_voice_transcripts"
    internal const val ACCOUNT_DISCLOSURE_CONSENT = "collie.android_auto.account_disclosure_consent"

    private val policyRevisionCounter = AtomicLong(1L)

    @JvmStatic
    val policyRevision: Long
      get() = policyRevisionCounter.get()

    @JvmStatic
    fun bumpPolicyRevision(): Long = policyRevisionCounter.incrementAndGet()
  }

  override fun onFirstEverAppLaunch() = Unit

  override val keysToIncludeInBackup: List<String> = emptyList()

  var connectedMode: ConnectedDeviceExposureMode
    get() = ConnectedDeviceExposureMode.fromStorageKey(getString(CONNECTED_MODE, null))
    set(value) {
      putString(CONNECTED_MODE, value.storageKey)
      bumpPolicyRevision()
    }

  var allowVoiceReplies: Boolean
    get() = getBoolean(ALLOW_VOICE_REPLIES, true)
    set(value) {
      putBoolean(ALLOW_VOICE_REPLIES, value)
      bumpPolicyRevision()
    }

  var alwaysWithholdExcluded: Boolean
    get() = getBoolean(ALWAYS_WITHHOLD_EXCLUDED, false)
    set(value) {
      putBoolean(ALWAYS_WITHHOLD_EXCLUDED, value)
      bumpPolicyRevision()
    }

  var suppressWatchBridgingForExcluded: Boolean
    get() = getBoolean(SUPPRESS_WATCH_BRIDGING_FOR_EXCLUDED, true)
    set(value) {
      putBoolean(SUPPRESS_WATCH_BRIDGING_FOR_EXCLUDED, value)
      bumpPolicyRevision()
    }

  var excludeDisappearing: Boolean
    get() = getBoolean(EXCLUDE_DISAPPEARING, true)
    set(value) {
      putBoolean(EXCLUDE_DISAPPEARING, value)
      bumpPolicyRevision()
    }

  var excludeViewOnce: Boolean
    get() = getBoolean(EXCLUDE_VIEW_ONCE, true)
    set(value) {
      putBoolean(EXCLUDE_VIEW_ONCE, value)
      bumpPolicyRevision()
    }

  var excludeArchived: Boolean
    get() = getBoolean(EXCLUDE_ARCHIVED, true)
    set(value) {
      putBoolean(EXCLUDE_ARCHIVED, value)
      bumpPolicyRevision()
    }

  var excludeMessageRequests: Boolean
    get() = getBoolean(EXCLUDE_MESSAGE_REQUESTS, true)
    set(value) {
      putBoolean(EXCLUDE_MESSAGE_REQUESTS, value)
      bumpPolicyRevision()
    }

  var excludeVoiceTranscripts: Boolean
    get() = getBoolean(EXCLUDE_VOICE_TRANSCRIPTS, true)
    set(value) {
      putBoolean(EXCLUDE_VOICE_TRANSCRIPTS, value)
      bumpPolicyRevision()
    }

  var accountDisclosureConsent: Boolean
    get() = getBoolean(ACCOUNT_DISCLOSURE_CONSENT, false)
    set(value) {
      putBoolean(ACCOUNT_DISCLOSURE_CONSENT, value)
      bumpPolicyRevision()
    }

  fun snapshot(): ConnectedDevicePolicySettings {
    return ConnectedDevicePolicySettings(
      connectedMode = connectedMode,
      allowVoiceReplies = allowVoiceReplies,
      alwaysWithholdExcluded = alwaysWithholdExcluded,
      suppressWatchBridgingForExcluded = suppressWatchBridgingForExcluded,
      excludeDisappearing = excludeDisappearing,
      excludeViewOnce = excludeViewOnce,
      excludeArchived = excludeArchived,
      excludeMessageRequests = excludeMessageRequests,
      excludeVoiceTranscripts = excludeVoiceTranscripts,
      accountDisclosureConsent = accountDisclosureConsent
    )
  }
}
