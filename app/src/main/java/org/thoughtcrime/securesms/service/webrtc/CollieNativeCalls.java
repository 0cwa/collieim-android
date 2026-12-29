/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.service.webrtc;

import androidx.annotation.NonNull;

import org.signal.core.models.recipients.RecipientId;
import org.signal.ringrtc.CallException;
import org.thoughtcrime.securesms.calls.permissions.CallPermissions;

/** Generation-checked native call guards that preserve RingRTC exception propagation. */
final class CollieNativeCalls {

  private CollieNativeCalls() {}

  static void nativeIfCurrent(long generation, @NonNull NativeAction action) throws CallException {
    CallException[] failure = new CallException[1];
    CallPermissions.runIfCurrent(generation, () -> {
      try {
        action.run();
      } catch (CallException e) {
        failure[0] = e;
      }
    });
    if (failure[0] != null) throw failure[0];
  }

  static void nativeIfGroupCurrent(long generation, @NonNull RecipientId recipientId, @NonNull NativeAction action) throws CallException {
    nativeIfCurrent(generation, () -> {
      // Credentials may block on network work while this group is blocked or left.
      // Those identity changes do not necessarily change the calling-policy generation.
      if (CallPermissions.canUseGroup(recipientId) && CallPermissions.isCurrent(generation)) action.run();
    });
  }

  interface NativeAction {
    void run() throws CallException;
  }
}
