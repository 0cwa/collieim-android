/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.service.webrtc;

import org.thoughtcrime.securesms.calls.permissions.CallPermissions;
import org.thoughtcrime.securesms.calls.runtime.CallRuntimePolicy;
import org.thoughtcrime.securesms.dependencies.AppDependencies;
import org.thoughtcrime.securesms.jobs.CallingAssetsDownloadJob;

/** Per-manager on-demand calling asset registration and one-shot download scheduling. */
final class CollieCallingAssets {

  private final boolean registerCallingAssets;
  private boolean assetsDownloadScheduled;

  CollieCallingAssets(boolean registerCallingAssets) {
    this.registerCallingAssets = registerCallingAssets;
  }

  void prepare() {
    if (!registerCallingAssets || !CallPermissions.isCallingAllowed()) return;
    CallingAssets.registerAssetsIfNeeded();
    if (!assetsDownloadScheduled && CallRuntimePolicy.isOnDemand()) {
      assetsDownloadScheduled = true;
      AppDependencies.getJobManager().add(new CallingAssetsDownloadJob());
    }
  }
}
