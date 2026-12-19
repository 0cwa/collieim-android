/* Copyright 2026 Collie contributors. SPDX-License-Identifier: AGPL-3.0-only */
package org.colliescribe.ipc.v1;

import android.os.ParcelFileDescriptor;
import org.colliescribe.ipc.v1.ITranscriptionCallback;

/** Prototype protocol. The broker authenticates the caller on every operation. */
interface ITranscriptionService {
  /** Returns a broker-issued generation; the callback echoes the challenge. */
  long handshake(long challenge, ITranscriptionCallback callback);
  /** Confirm the callback response from the authenticated client UID. */
  void confirmHandshake(long challenge, long generation, ITranscriptionCallback callback);
  void closeHandshake(long generation, ITranscriptionCallback callback);
  /** Returns a positive session ID, or zero when the request was not accepted. */
  long transcribe(long generation, long requestId, in ParcelFileDescriptor audio, String mimeType, ITranscriptionCallback callback);
  /** Idempotent cancellation of a session owned by the caller. */
  void cancel(long generation, long sessionId, ITranscriptionCallback callback);
}
