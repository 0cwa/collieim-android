/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package org.thoughtcrime.securesms.service.webrtc;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.signal.core.util.eventbus.EventBus;
import org.thoughtcrime.securesms.calls.permissions.CallPermissions;
import org.thoughtcrime.securesms.calls.permissions.CallSessionKey;
import org.thoughtcrime.securesms.calls.runtime.CallRuntime;
import org.thoughtcrime.securesms.events.CallStartEvent;
import org.thoughtcrime.securesms.events.WebRtcViewModel;
import org.thoughtcrime.securesms.groups.v2.admission.GroupAdmission;
import org.thoughtcrime.securesms.recipients.Recipient;
import org.thoughtcrime.securesms.service.webrtc.state.WebRtcServiceState;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.thoughtcrime.securesms.events.WebRtcViewModel.State.NETWORK_FAILURE;

/** Tracks local call-start attempts, cancellation, supersession, and lobby handoff. */
final class CollieLocalStarts {

  private final Supplier<WebRtcServiceState> state;
  private final AtomicLong localAttempt = new AtomicLong();
  private final Object localStartLock = new Object();
  @Nullable private volatile CallStartEvent pendingLocalStart;
  @Nullable private LocalStart lastLocalStart;
  @Nullable private volatile LocalStart localSessionOrigin;
  private volatile long dispatchedLocalAttempt;

  CollieLocalStarts(@NonNull Supplier<WebRtcServiceState> state) {
    this.state = state;
  }

  @Nullable CallStartEvent pending() {
    return pendingLocalStart;
  }

  @Nullable CallStartEvent latest() {
    synchronized (localStartLock) {
      return lastLocalStart != null ? lastLocalStart.snapshot : null;
    }
  }

  long dispatchedAttempt() {
    return dispatchedLocalAttempt;
  }

  long version() {
    return localAttempt.get();
  }

  void onIdle() {
    dispatchedLocalAttempt = 0;
  }

  @NonNull Attempt begin(@NonNull Recipient recipient, boolean preJoin) {
    long generation = CallPermissions.generation();
    CallStartEvent pending;
    CallStartEvent superseded;
    LocalStart origin;
    synchronized (localStartLock) {
      pending = new CallStartEvent(localAttempt.incrementAndGet(), recipient.getId(), preJoin);
      WebRtcServiceState current = state.get();
      LocalStart predecessor = localSessionOrigin;
      boolean ownsLobby = !preJoin && current.getCallInfoState().getCallState() == WebRtcViewModel.State.CALL_PRE_JOIN &&
                          predecessor != null && dispatchedLocalAttempt == predecessor.event.getAttemptId() &&
                          current.getCallInfoState().getCallRecipient().getId().equals(recipient.getId()) &&
                          predecessor.event.getRecipientId().equals(recipient.getId());
      origin = new LocalStart(pending, ownsLobby ? predecessor : null);
      superseded = pendingLocalStart == null ? null : pendingLocalStart.completed(CallRuntime.Result.CANCELLED);
      lastLocalStart = origin;
      pendingLocalStart = pending;
    }
    // Never invoke subscribers under localStartLock: a UI subscriber may resolve a recipient
    // while a database mutation is synchronously invalidating this local start.
    if (superseded != null) EventBus.getDefault().post(superseded);
    EventBus.getDefault().post(pending);
    return new Attempt(generation, recipient, preJoin, origin);
  }

  void invalidate(@NonNull CallRuntime.Result result) {
    invalidate(result, () -> {});
  }

  void invalidate(@NonNull CallRuntime.Result result, @NonNull Runnable beforeNotification) {
    CallStartEvent completed = null;
    synchronized (localStartLock) {
      localAttempt.incrementAndGet();
      CallStartEvent pending = pendingLocalStart;
      pendingLocalStart = null;
      if (pending != null && lastLocalStart != null) {
        lastLocalStart.cancelled.set(true);
        completed = pending.completed(result);
        lastLocalStart.snapshot = completed;
      }
    }
    beforeNotification.run();
    if (completed != null) EventBus.getDefault().post(completed);
  }

  boolean cancel(long attemptId, @NonNull Consumer<SignalCallManager.ProcessAction> enqueue) {
    LocalStart origin;
    CallStartEvent completed;
    boolean wasPending;
    synchronized (localStartLock) {
      if (lastLocalStart == null || lastLocalStart.event.getAttemptId() != attemptId || localAttempt.get() != attemptId) return false;
      origin = lastLocalStart;
      origin.cancelled.set(true);
      completed = origin.event.completed(CallRuntime.Result.CANCELLED);
      origin.snapshot = completed;
      // A queued Join owns the same recipient's existing lobby even before it acquires a session
      // token of its own. Closing that starting screen must also release that lobby's resources.
      if (origin.predecessor != null) origin.predecessor.cancelled.set(true);
      localAttempt.incrementAndGet();
      wasPending = pendingLocalStart == origin.event;
      if (wasPending) pendingLocalStart = null;
    }
    if (wasPending) EventBus.getDefault().post(completed);
    WebRtcServiceState current = state.get();
    if (current.getCallInfoState().getActivePeer() == null && current.getCallInfoState().getGroupCall() == null) {
      endLocalSession(origin);
      if (origin.predecessor != null) endLocalSession(origin.predecessor);
    }
    // Completion can race the main thread receiving its first native-state event. Teardown the
    // same attempt in that case, without allowing an old Activity to stop a newer local start.
    enqueue.accept((s, p) -> cleanupLocalStart(s, origin));
    return true;
  }

  void cancelIfCurrent(long observedLocalStartVersion, @NonNull Consumer<SignalCallManager.ProcessAction> enqueue) {
    LocalStart origin;
    WebRtcServiceState observedState = state.get();
    synchronized (localStartLock) {
      if (localAttempt.get() != observedLocalStartVersion) return;
      origin = lastLocalStart != null && lastLocalStart.event.getAttemptId() == observedLocalStartVersion ? lastLocalStart : null;
    }
    boolean local = origin != null && (pendingLocalStart == origin.event ||
                                      (origin.session != null && origin.session.equals(CallPermissions.currentOutgoingSession(origin.event.getRecipientId()))));
    if (local) {
      cancel(observedLocalStartVersion, enqueue);
    } else {
      // Incoming/non-local screens have no outgoing token. Preserve their ordinary queued
      // teardown only while both the local-intent version and native state still match.
      enqueue.accept((s, p) -> {
        if (localAttempt.get() != observedLocalStartVersion ||
            s.getActionProcessor() != observedState.getActionProcessor() ||
            s.getCallInfoState().getCallState() != WebRtcViewModel.State.CALL_PRE_JOIN ||
            !s.getCallInfoState().getCallRecipient().getId().equals(observedState.getCallInfoState().getCallRecipient().getId())) return s;
        CallPermissions.endAllSessions();
        return p.handleCancelPreJoinCall(s);
      });
    }
  }

  void cancelPendingSessions() {
    invalidate(CallRuntime.Result.CANCELLED);
    WebRtcServiceState current = state.get();
    // Established calls need their original session long enough to issue normal teardown/cleanup
    // permits. Cold requests have no native resources and must be revoked without waiting for init.
    if (current.getCallInfoState().getActivePeer() == null && current.getCallInfoState().getGroupCall() == null) {
      CallPermissions.endAllSessions();
    }
  }

  private void completeLocalStart(@NonNull CallStartEvent pending, @NonNull CallRuntime.Result result) {
    CallStartEvent completed = pending.completed(result);
    synchronized (localStartLock) {
      if (pendingLocalStart != pending) return;
      pendingLocalStart = null;
      if (lastLocalStart != null && lastLocalStart.event == pending) lastLocalStart.snapshot = completed;
    }
    EventBus.getDefault().post(completed);
  }

  private @NonNull WebRtcServiceState cleanupLocalStart(@NonNull WebRtcServiceState currentState, @NonNull LocalStart origin) {
    if (origin.predecessor != null && origin.predecessor.cancelled.get()) {
      currentState = cleanupLocalStart(currentState, origin.predecessor);
    }
    if (dispatchedLocalAttempt == origin.event.getAttemptId() &&
        currentState.getCallInfoState().getCallRecipient().getId().equals(origin.event.getRecipientId()) &&
        currentState.getCallInfoState().getCallState() != WebRtcViewModel.State.CALL_INCOMING) {
      WebRtcActionProcessor processor = currentState.getActionProcessor();
      currentState = origin.event.isPreJoin() ? processor.handleCancelPreJoinCall(currentState) : processor.handleLocalHangup(currentState);
      dispatchedLocalAttempt = 0;
    }
    endLocalSession(origin);
    return currentState;
  }

  private void endLocalSession(@NonNull LocalStart origin) {
    CallSessionKey session = origin.session;
    if (session != null) CallPermissions.endSession(session);
  }

  final class Attempt {
    final long generation;
    private final Recipient recipient;
    private final boolean preJoin;
    private final LocalStart origin;
    private final AtomicBoolean handedOff = new AtomicBoolean();

    private Attempt(long generation, @NonNull Recipient recipient, boolean preJoin, @NonNull LocalStart origin) {
      this.generation = generation;
      this.recipient = recipient;
      this.preJoin = preJoin;
      this.origin = origin;
    }

    boolean authorized() {
      return !origin.cancelled.get() && localAttempt.get() == origin.event.getAttemptId() &&
             !GroupAdmission.isHeld(recipient) && CallPermissions.canStartCall(recipient);
    }

    @NonNull WebRtcServiceState dispatch(@NonNull WebRtcServiceState s, @NonNull SignalCallManager.ProcessAction action) {
      // A cancellation may be accepted before its cleanup enters this queue. Finish that exact
      // predecessor before admitting a replacement, including a replacement for the same peer.
      if (localSessionOrigin != null && localSessionOrigin.cancelled.get()) {
        s = cleanupLocalStart(s, localSessionOrigin);
      }
      if (!authorized()) return s;
      Recipient target = Recipient.resolved(recipient.getId());
      if (GroupAdmission.isHeld(target)) return s;
      origin.session = CallPermissions.beginOutgoingSession(target.getId());
      if (origin.session == null) return s;
      LocalStart previousOrigin = localSessionOrigin;
      boolean ownsNewGrant = previousOrigin == null || !origin.session.equals(previousOrigin.session);
      if (!authorized() || !CallPermissions.isCurrent(generation)) {
        if (ownsNewGrant) endLocalSession(origin);
        origin.session = null;
        return s;
      }
      // Pressing Join remains fresh local consent, using the existing Part 1 session contract.
      if (!preJoin && (target.isGroup() || target.isCallLink()) && !CallPermissions.activateGroup(target.getId())) {
        if (ownsNewGrant) endLocalSession(origin);
        origin.session = null;
        return s;
      }
      long previousAttempt = dispatchedLocalAttempt;
      dispatchedLocalAttempt = origin.event.getAttemptId();
      WebRtcServiceState next;
      try {
        next = action.process(s, s.getActionProcessor());
        handedOff.set(next != s);
      } finally {
        if (handedOff.get()) {
          localSessionOrigin = origin;
        } else {
          dispatchedLocalAttempt = previousAttempt;
          if (ownsNewGrant) endLocalSession(origin);
          origin.session = null;
        }
      }
      if (origin.cancelled.get()) next = cleanupLocalStart(next, origin);
      return next;
    }

    void complete(@NonNull CallRuntime.Result result, @NonNull BiConsumer<WebRtcServiceState, Long> publishFailure) {
      boolean stillAuthorized = authorized() && CallPermissions.isCurrent(generation);
      if (result == CallRuntime.Result.FAILED && stillAuthorized) {
        // Publish the existing failed-call UI from managed state. No processor reset/EGL access is
        // safe when creation failed. A later user attempt reports the same failure without retry.
        WebRtcServiceState failed = state.get().builder().changeCallInfoState()
                                         .callRecipient(recipient).callState(NETWORK_FAILURE).build();
        publishFailure.accept(failed, origin.event.getAttemptId());
      }
      // A competing session may reject beginOutgoing without changing managed call state.
      // Do not leave a starting screen alive for an operation that produced no call.
      WebRtcServiceState current = state.get();
      boolean hasCallState = current.getCallInfoState().getCallState() != WebRtcViewModel.State.IDLE &&
                             current.getCallInfoState().getCallRecipient().getId().equals(origin.event.getRecipientId());
      completeLocalStart(origin.event, (result == CallRuntime.Result.DISPATCHED && (!handedOff.get() || !hasCallState)) || !stillAuthorized ? CallRuntime.Result.DENIED : result);
    }
  }

  private static final class LocalStart {
    final CallStartEvent event;
    // Read and written only under localStartLock; unlike notifications, this survives late delivery.
    CallStartEvent snapshot;
    @Nullable final LocalStart predecessor;
    final AtomicBoolean cancelled = new AtomicBoolean();
    @Nullable volatile CallSessionKey session;

    LocalStart(CallStartEvent event, @Nullable LocalStart predecessor) {
      this.event = event;
      this.snapshot = event;
      this.predecessor = predecessor;
    }
  }
}
