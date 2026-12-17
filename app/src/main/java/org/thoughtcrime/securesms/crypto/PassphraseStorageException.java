package org.thoughtcrime.securesms.crypto;

/** A passphrase preference write failed and the previous wrapper was durably restored. */
public final class PassphraseStorageException extends RuntimeException {
  public PassphraseStorageException(String message) {
    super(message);
  }
}
