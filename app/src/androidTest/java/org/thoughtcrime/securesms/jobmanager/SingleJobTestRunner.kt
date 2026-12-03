/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.jobmanager

import android.app.Application

/** Run a persisted job through the real controller without starting unrelated startup jobs. */
internal fun JobManager.startSingleJobTestRunner(application: Application, jobId: String) {
  val controller = JobManager::class.java.getDeclaredField("jobController").apply { isAccessible = true }
    .get(this) as JobController
  JobRunner(application, "Barkup-restart-test", controller, { it.id == jobId }, 60_000L).apply {
    isDaemon = true
    start()
  }
}
