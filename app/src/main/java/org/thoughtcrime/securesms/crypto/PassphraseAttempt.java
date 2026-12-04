package org.thoughtcrime.securesms.crypto;

import java.util.concurrent.atomic.AtomicReference;

/** Coordinates cancellation with the durable passphrase-wrapper switch. */
public final class PassphraseAttempt {

  private enum State {
    ACTIVE,
    CANCELLED,
    SWITCH_AUTHORIZED,
    SWITCH_AUTHORIZED_CANCELLED
  }

  private final AtomicReference<State> state = new AtomicReference<>(State.ACTIVE);
  private final Runnable beforeSwitchDecision;
  private final Runnable afterSwitchAuthorization;

  public PassphraseAttempt() {
    this(null, null);
  }

  PassphraseAttempt(Runnable beforeSwitchDecision, Runnable afterSwitchAuthorization) {
    this.beforeSwitchDecision = beforeSwitchDecision;
    this.afterSwitchAuthorization = afterSwitchAuthorization;
  }

  /**
   * Marks this attempt stale. If the durable switch already won, the switch continues but its
   * result must not be published to the UI or cached by this attempt. Returns true only when
   * cancellation won before the durable switch decision.
   */
  public boolean cancel() {
    while (true) {
      State current = state.get();
      if (current == State.CANCELLED || current == State.SWITCH_AUTHORIZED_CANCELLED) {
        return false;
      }

      State cancelled = current == State.ACTIVE ? State.CANCELLED : State.SWITCH_AUTHORIZED_CANCELLED;
      if (state.compareAndSet(current, cancelled)) {
        return current == State.ACTIVE;
      }
    }
  }

  public boolean isCancelled() {
    State current = state.get();
    return current == State.CANCELLED || current == State.SWITCH_AUTHORIZED_CANCELLED;
  }

  /**
   * Claims the one durable wrapper-switch decision. A successful claim wins over later cancel
   * requests, which only mark the eventual result stale.
   */
  public boolean authorizeDurableSwitch() {
    return authorizeDurableSwitch(null);
  }

  /** Runs a final domain check and then makes the cancellation decision immediately before commit. */
  public boolean authorizeDurableSwitch(Runnable decisionGate) {
    if (beforeSwitchDecision != null) {
      beforeSwitchDecision.run();
    }
    if (decisionGate != null) {
      decisionGate.run();
    }
    boolean authorized = state.compareAndSet(State.ACTIVE, State.SWITCH_AUTHORIZED);
    if (authorized && afterSwitchAuthorization != null) {
      afterSwitchAuthorization.run();
    }
    return authorized;
  }
}
