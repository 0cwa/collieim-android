package org.thoughtcrime.securesms.crypto;

/** The passphrase wrapper may have switched, so the app must reconcile persisted state on restart. */
public final class PassphrasePersistenceUncertainException extends RuntimeException {
  public PassphrasePersistenceUncertainException(String message) {
    super(message);
  }
}
