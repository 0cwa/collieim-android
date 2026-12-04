package org.thoughtcrime.securesms.crypto;

/** A passphrase-specific Keystore operation was denied because Android considers the device locked. */
public final class DeviceLockedException extends RuntimeException {
  public DeviceLockedException(Throwable cause) {
    super(cause);
  }

  public DeviceLockedException() {
    super();
  }
}
